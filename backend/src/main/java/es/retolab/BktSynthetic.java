package es.retolab;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Generador sintético determinista de perfiles para la evaluación de R-603.
 * Solo existe para el harness de evaluación y sus pruebas: no se cablea a
 * ningún endpoint ni alimenta indicadores, progreso o calibración alguna.
 *
 * <p>Cada perfil es un concepto con probabilidad de acierto conocida por
 * tramos: constante antes de {@code switchAt} y otra después (salto brusco
 * de aprendizaje: simplificación declarada, no una afirmación sobre cómo
 * se aprende de verdad). El quinto perfil es plano —nunca despega— como
 * contrapunto honesto: ahí la línea base histórica debe ganar. El simulador
 * SÍ genera fallos, y eso no los convierte en evidencia real: la política
 * v1 sobre datos almacenados sigue sin negativos fiables (ver BktShadow).
 *
 * <p>Un único {@link Random} con semilla recorre los perfiles en su orden
 * declarado y los intentos en orden: misma semilla, mismos números.
 */
final class BktSynthetic {

    /** Semilla fijada en código: R-603 evaluada el 2026-12-11. */
    static final long SEED = 60320261211L;

    /** Perfil por tramos: probabilidad conocida antes/después del intento {@code switchAt}. */
    record Profile(String concept, int attempts, int switchAt,
                   double probabilityBefore, double probabilityAfter) {
        Profile {
            if (concept == null || concept.isBlank()) {
                throw new IllegalArgumentException("El concepto del perfil no es válido.");
            }
            if (attempts <= 0 || switchAt < 0 || switchAt > attempts) {
                throw new IllegalArgumentException("Tramos del perfil no válidos.");
            }
            checkProbability("probabilityBefore", probabilityBefore);
            checkProbability("probabilityAfter", probabilityAfter);
        }

        private static void checkProbability(String name, double value) {
            if (!Double.isFinite(value) || value < 0.0 || value > 1.0) {
                throw new IllegalArgumentException(
                        "Probabilidad del simulador («" + name + "») no válida: debe estar en [0,1].");
            }
        }
    }

    /** Secuencia generada de un perfil, en orden de intento. */
    record Sequence(String concept, List<Boolean> outcomes) {
        Sequence {
            outcomes = List.copyOf(outcomes);
        }
    }

    /** Perfiles declarados: cuatro con salto de aprendizaje y uno plano sin despegue. */
    static final List<Profile> PROFILES = List.of(
            new Profile("Bucles", 120, 40, 0.25, 0.90),
            new Profile("Arrays", 120, 25, 0.20, 0.85),
            new Profile("Cadenas", 120, 60, 0.30, 0.90),
            new Profile("Condicionales", 120, 15, 0.20, 0.80),
            new Profile("Recursión (plana)", 80, 80, 0.35, 0.35));

    private BktSynthetic() {
    }

    static List<Sequence> generate() {
        return generate(SEED);
    }

    /** Genera todas las secuencias con la semilla dada, en orden declarado. */
    static List<Sequence> generate(long seed) {
        var random = new Random(seed);
        var sequences = new ArrayList<Sequence>(PROFILES.size());
        for (Profile profile : PROFILES) {
            var outcomes = new ArrayList<Boolean>(profile.attempts());
            for (int attempt = 0; attempt < profile.attempts(); attempt++) {
                double probability = attempt < profile.switchAt()
                        ? profile.probabilityBefore() : profile.probabilityAfter();
                outcomes.add(random.nextDouble() < probability);
            }
            sequences.add(new Sequence(profile.concept(), outcomes));
        }
        return List.copyOf(sequences);
    }
}
