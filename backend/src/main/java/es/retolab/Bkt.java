package es.retolab;

import java.math.BigInteger;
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
     * Rechaza solo la probabilidad cero EXACTA con {@link IllegalArgumentException}:
     * ante una observación no evaluable no se actualiza.
     *
     * <p>La actualización se calcula en aritmética racional exacta sobre los
     * valores binarios que representan los {@code double} de entrada (los
     * complementos {@code 1-S} y {@code 1-G} también se forman exactos), con
     * un único redondeo final al {@code double} más cercano (empates a par).
     * Así, masas positivas que en {@code double} redondearían a 0 —p. ej.
     * {@code Double.MIN_VALUE * 0.5}— no se rechazan ni producen un 0
     * incorrecto: sin suelo de evidencia inventado, la única probabilidad
     * rechazada es la exactamente cero.
     */
    static double update(Params params, double mastery, boolean correct) {
        checkMastery(mastery);
        Rational p = Rational.of(mastery);
        Rational slip = Rational.of(params.slip());
        Rational guess = Rational.of(params.guess());
        Rational a = correct ? Rational.oneMinus(slip) : slip;
        Rational b = correct ? guess : Rational.oneMinus(guess);
        Rational numerator = p.multiply(a);
        Rational denominator = numerator.add(Rational.oneMinus(p).multiply(b));
        if (denominator.numerator().signum() == 0) {
            throw new IllegalArgumentException(
                    "Resultado BKT de probabilidad cero: no se actualiza ante una observación no evaluable.");
        }
        Rational q = numerator.divide(denominator);
        Rational posterior = q.add(Rational.oneMinus(q).multiply(Rational.of(params.transition())));
        return posterior.toNearestDouble();
    }

    /** Racional exacto no negativo (denominador &gt;0, reducido) de un valor en [0,1]. */
    private record Rational(BigInteger numerator, BigInteger denominator) {
        private static final Rational ZERO = new Rational(BigInteger.ZERO, BigInteger.ONE);
        private static final Rational ONE = new Rational(BigInteger.ONE, BigInteger.ONE);
        private static final long FRACTION_MASK = (1L << 52) - 1;

        Rational {
            if (denominator.signum() <= 0) {
                throw new IllegalArgumentException("Denominador racional no positivo.");
            }
            if (numerator.signum() == 0) {
                denominator = BigInteger.ONE;
            } else {
                BigInteger gcd = numerator.abs().gcd(denominator);
                numerator = numerator.divide(gcd);
                denominator = denominator.divide(gcd);
            }
        }

        /** Valor exacto del {@code double} finito y &gt;= 0 (mantisa × 2^exponente). */
        static Rational of(double value) {
            if (value == 0.0) {
                return ZERO;
            }
            long bits = Double.doubleToRawLongBits(value);
            long fraction = bits & FRACTION_MASK;
            int biasedExponent = (int) ((bits >>> 52) & 0x7ffL);
            BigInteger mantissa;
            int exponent;
            if (biasedExponent == 0) { // subnormal: sin bit implícito
                mantissa = BigInteger.valueOf(fraction);
                exponent = -1074;
            } else {
                mantissa = BigInteger.valueOf(fraction | (1L << 52));
                exponent = biasedExponent - 1075;
            }
            return exponent >= 0
                    ? new Rational(mantissa.shiftLeft(exponent), BigInteger.ONE)
                    : new Rational(mantissa, BigInteger.ONE.shiftLeft(-exponent));
        }

        static Rational oneMinus(Rational value) {
            return new Rational(value.denominator.subtract(value.numerator), value.denominator);
        }

        Rational add(Rational other) {
            return new Rational(
                    numerator.multiply(other.denominator).add(other.numerator.multiply(denominator)),
                    denominator.multiply(other.denominator));
        }

        Rational multiply(Rational other) {
            return new Rational(numerator.multiply(other.numerator), denominator.multiply(other.denominator));
        }

        Rational divide(Rational other) {
            return new Rational(numerator.multiply(other.denominator), denominator.multiply(other.numerator));
        }

        /** Único redondeo: {@code double} más cercano a este racional en [0,1], empates a par. */
        double toNearestDouble() {
            if (numerator.signum() == 0) {
                return 0.0;
            }
            int candidate = numerator.bitLength() - denominator.bitLength();
            boolean atLeastCandidate = candidate >= 0
                    ? numerator.compareTo(denominator.shiftLeft(candidate)) >= 0
                    : numerator.shiftLeft(-candidate).compareTo(denominator) >= 0;
            int exponent = atLeastCandidate ? candidate : candidate - 1;
            if (exponent < -1022) { // subnormal: escala fija 2^1074
                BigInteger scaled = roundScaled(1074);
                if (scaled.equals(BigInteger.ONE.shiftLeft(52))) {
                    return Double.longBitsToDouble(1L << 52); // menor normal
                }
                return Double.longBitsToDouble(scaled.longValueExact());
            }
            BigInteger mantissa = roundScaled(52 - exponent);
            if (mantissa.equals(BigInteger.ONE.shiftLeft(53))) {
                mantissa = mantissa.shiftRight(1);
                exponent++;
            }
            if (exponent > 1023) {
                return Double.POSITIVE_INFINITY;
            }
            long bits = ((long) (exponent + 1023) << 52) | (mantissa.longValueExact() - (1L << 52));
            return Double.longBitsToDouble(bits);
        }

        /** {@code round(numerador/denominador × 2^shift)} con empates a par. */
        private BigInteger roundScaled(int shift) {
            BigInteger scaledNumerator = numerator;
            BigInteger scaledDenominator = denominator;
            if (shift >= 0) {
                scaledNumerator = numerator.shiftLeft(shift);
            } else {
                scaledDenominator = denominator.shiftLeft(-shift);
            }
            BigInteger[] quotientRemainder = scaledNumerator.divideAndRemainder(scaledDenominator);
            BigInteger quotient = quotientRemainder[0];
            int comparison = quotientRemainder[1].shiftLeft(1).compareTo(scaledDenominator);
            if (comparison > 0 || (comparison == 0 && quotient.testBit(0))) {
                quotient = quotient.add(BigInteger.ONE);
            }
            return quotient;
        }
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
