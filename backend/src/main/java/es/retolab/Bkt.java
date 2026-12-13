package es.retolab;

import java.util.ArrayList;
import java.util.List;

/**
 * Núcleo matemático puro del prototipo BKT clásico (Corbett y Anderson),
 * R-602, política {@code bkt-v1}. Sin base de datos ni efectos laterales:
 * {@code replay} es una función determinista de la secuencia de resultados.
 *
 * <p>Formulación fijada en docs/learning-engine.md. Con {@code p} =
 * P(sabe), {@code a=P(resultado|sabe)} y {@code b=P(resultado|no sabe)}:
 * se actualiza con {@code q=pa/(pa+(1-p)b)} y después
 * {@code p'=q+(1-q)T}. Para acierto, {@code (a,b)=(1-S,G)}; para fallo,
 * {@code (a,b)=(S,1-G)}. La predicción antes del siguiente intento es
 * {@code p(1-S)+(1-p)G}.
 *
 * <p>Los parámetros por defecto son el vector sintético de referencia de
 * esa documentación —(L0,T,G,S)=(0.30,0.15,0.20,0.10): predicción 0.41,
 * estado tras acierto 0.709756, tras fallo 0.193220—. Son valores de
 * prueba, SIN CALIBRAR con datos reales (la calibración es R-603).
 */
final class Bkt {
    static final String VERSION = "bkt-v1";

    /** Vector sintético de referencia (sin calibrar), política bkt-v1. */
    static final Params SYNTHETIC_V1 = new Params(0.30, 0.15, 0.20, 0.10);

    private Bkt() {
    }

    /**
     * Parámetros versionados: probabilidad inicial de saber (L0),
     * transición de aprendizaje (T), adivinación (G) y desliz
     * (S). Deben ser finitos y estar en [0,1]; los extremos que producen
     * probabilidad cero para un resultado concreto son construibles y se
     * rechazan al actualizar (ver {@link #update}).
     */
    record Params(double initialMastery, double transition, double guess, double slip) {
        Params {
            check("initialMastery", initialMastery);
            check("transition", transition);
            check("guess", guess);
            check("slip", slip);
        }

        private static void check(String name, double value) {
            if (!Double.isFinite(value) || value < 0.0 || value > 1.0) {
                throw new IllegalArgumentException(
                        "Parámetro BKT no válido («" + name + "»): debe ser finito y estar en [0,1].");
            }
        }
    }

    /** Predicción de acierto antes del siguiente intento: p(1-S)+(1-p)G. */
    static double predict(Params params, double mastery) {
        checkMastery(mastery);
        return mastery * (1.0 - params.slip()) + (1.0 - mastery) * params.guess();
    }

    /**
     * Actualiza el mastery tras un resultado (acierto si {@code correct}).
     * Rechaza un resultado de probabilidad cero (denominador 0 o
     * {@code q} no finito) con {@link IllegalArgumentException}: ante una
     * observación no evaluable no se actualiza.
     */
    static double update(Params params, double mastery, boolean correct) {
        checkMastery(mastery);
        double a = correct ? 1.0 - params.slip() : params.slip();
        double b = correct ? params.guess() : 1.0 - params.guess();
        double numerator = mastery * a;
        double denominator = numerator + (1.0 - mastery) * b;
        if (denominator == 0.0 || !Double.isFinite(denominator)) {
            throw new IllegalArgumentException(
                    "Resultado BKT de probabilidad cero: no se actualiza ante una observación no evaluable.");
        }
        double q = numerator / denominator;
        if (!Double.isFinite(q)) {
            throw new IllegalArgumentException(
                    "Resultado BKT no finito: no se actualiza ante una observación no evaluable.");
        }
        return q + (1.0 - q) * params.transition();
    }

    /**
     * Reproduce la secuencia de resultados desde {@code initialMastery}
     * y devuelve la serie de estados posteriores (uno por resultado, en
     * orden). Sin efectos laterales: la lista de entrada no se modifica
     * y la misma entrada produce siempre la misma salida.
     */
    static List<Double> replay(Params params, List<Boolean> outcomes) {
        var states = new ArrayList<Double>(outcomes.size());
        double mastery = params.initialMastery();
        for (boolean correct : outcomes) {
            mastery = update(params, mastery, correct);
            states.add(mastery);
        }
        return List.copyOf(states);
    }

    private static void checkMastery(double mastery) {
        if (!Double.isFinite(mastery) || mastery < 0.0 || mastery > 1.0) {
            throw new IllegalArgumentException("Mastery BKT no válido: debe ser finito y estar en [0,1].");
        }
    }
}
