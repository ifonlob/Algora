package es.retolab;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Núcleo matemático puro del prototipo Elo personal en modo sombra (R-608,
 * política {@code elo-v1}). Sin base de datos ni efectos laterales:
 * {@code replay} es una función determinista de la secuencia de eventos.
 *
 * <p>Formulación fijada en docs/learning-engine.md:
 * {@code E = 1/(1+10^((D−R)/400))} y {@code R' = R + K(S−E)}, con
 * dificultades {@code D} fijas por problema (anclas por nivel revisado,
 * nunca por volumen). Sin observaciones cruzadas de otros estudiantes no
 * se identifica ninguna dificultad poblacional: esto es un modelo
 * monousuario de seguimiento, no una clasificación de retos.
 *
 * <p>Los parámetros por defecto son hipótesis iniciales SIN CALIBRAR
 * (la calibración monousuario no es posible en v1): K=32, rating inicial
 * 1200 y anclas por nivel 1–5 de 800/1000/1200/1400/1600, espaciadas 200
 * puntos con el nivel 3 anclado en el rating inicial (un primer acierto
 * de nivel 3 tiene E=0.5 y suma K/2). Cambiarlos exige una política nueva.
 */
final class Elo {
    static final String VERSION = "elo-v1";

    /** Banda de éxito 0.60–0.80: hipótesis a mostrar con soporte, no verdad. */
    static final double BAND_MIN = 0.60;
    static final double BAND_MAX = 0.80;

    /** Parámetros iniciales sin calibrar de la política elo-v1. */
    static final Params INITIAL_V1 = new Params(1200.0, 32.0,
            Map.of(1, 800.0, 2, 1000.0, 3, 1200.0, 4, 1400.0, 5, 1600.0));

    private Elo() {
    }

    /**
     * Parámetros versionados: rating inicial, factor K (finito y &gt;0) y
     * dificultad anclada por nivel revisado. El mapa debe cubrir
     * exactamente los niveles 1–5 con dificultades finitas; el nivel sale
     * de la clasificación revisada vigente/fijada, nunca del volumen.
     */
    record Params(double initialRating, double k, Map<Integer, Double> difficultyByLevel) {
        Params {
            if (!Double.isFinite(initialRating)) {
                throw new IllegalArgumentException("Rating inicial Elo no válido: debe ser finito.");
            }
            if (!Double.isFinite(k) || k <= 0.0) {
                throw new IllegalArgumentException("Factor K Elo no válido: debe ser finito y mayor que 0.");
            }
            if (difficultyByLevel == null || !difficultyByLevel.keySet().equals(java.util.Set.of(1, 2, 3, 4, 5))) {
                throw new IllegalArgumentException(
                        "Anclas Elo no válidas: el mapa debe cubrir exactamente los niveles 1–5.");
            }
            for (double difficulty : difficultyByLevel.values()) {
                if (!Double.isFinite(difficulty)) {
                    throw new IllegalArgumentException("Ancla Elo no válida: cada dificultad debe ser finita.");
                }
            }
            difficultyByLevel = Collections.unmodifiableMap(new TreeMap<>(difficultyByLevel));
        }

        /** Dificultad anclada para un nivel revisado 1–5; otro nivel se rechaza. */
        double difficultyForLevel(int level) {
            Double difficulty = difficultyByLevel.get(level);
            if (difficulty == null) {
                throw new IllegalArgumentException("Nivel Elo no válido: debe estar entre 1 y 5.");
            }
            return difficulty;
        }
    }

    /** Un evento Elo ya anclado: dificultad fija D y resultado S∈{0,1}. */
    record Event(double difficulty, int score) {
    }

    /**
     * Esperanza de éxito {@code E=1/(1+10^((D−R)/400))}, calculada con la
     * logística equivalente para no desbordar la exponencial. Para
     * entradas finitas el resultado está en [0,1] y en (0,1) salvo
     * saturación: con una diferencia extrema la esperanza matemática
     * positiva no es representable en double y el resultado satura a 0
     * o a 1 (nunca fuera del intervalo). Entradas no finitas se rechazan.
     */
    static double expected(double rating, double difficulty) {
        checkFinite("rating", rating);
        checkFinite("difficulty", difficulty);
        double exponent = (difficulty - rating) * (Math.log(10.0) / 400.0);
        if (exponent >= 0.0) {
            double term = Math.exp(-exponent);
            return term / (1.0 + term);
        }
        double term = Math.exp(exponent);
        return 1.0 / (1.0 + term);
    }

    /**
     * Actualiza el rating: {@code R' = R + K(S−E)}. Solo admite
     * {@code S∈{0,1}} y entradas finitas; cualquier otro resultado se
     * rechaza sin tocar el estado conceptual. Un resultado no finito por
     * desbordamiento (p. ej. {@code R+K/2} en el punto medio sobre
     * {@code Double.MAX_VALUE}) también se rechaza: nunca se publica un
     * rating infinito como si fuera un estado.
     */
    static double update(Params params, double rating, double difficulty, int score) {
        if (score != 0 && score != 1) {
            throw new IllegalArgumentException("Resultado Elo no válido: S debe ser 0 o 1.");
        }
        double updated = rating + params.k() * (score - expected(rating, difficulty));
        if (!Double.isFinite(updated)) {
            throw new IllegalArgumentException(
                    "Resultado Elo no finito: no se actualiza ante un desbordamiento.");
        }
        return updated;
    }

    /**
     * Reproduce la secuencia de eventos desde {@code initialRating} y
     * devuelve la serie de ratings posteriores (uno por evento, en
     * orden). Sin efectos laterales: la lista de entrada no se modifica
     * y la misma entrada produce siempre la misma salida.
     */
    static List<Double> replay(Params params, List<Event> events) {
        var states = new ArrayList<Double>(events.size());
        double rating = params.initialRating();
        for (Event event : events) {
            rating = update(params, rating, event.difficulty(), event.score());
            states.add(rating);
        }
        return List.copyOf(states);
    }

    /**
     * ¿Está la esperanza en la banda hipótesis de éxito 0.60–0.80
     * (inclusive)? Es una hipótesis que se muestra con su conteo de
     * soporte, no un criterio de corrección ni de dominio.
     */
    static boolean inHypothesisBand(double expected) {
        if (!Double.isFinite(expected) || expected < 0.0 || expected > 1.0) {
            throw new IllegalArgumentException("Esperanza Elo no válida: debe ser finita y estar en [0,1].");
        }
        return expected >= BAND_MIN && expected <= BAND_MAX;
    }

    private static void checkFinite(String name, double value) {
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException("«" + name + "» Elo no válido: debe ser finito.");
        }
    }
}
