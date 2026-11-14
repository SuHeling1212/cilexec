package com.follarce.fcl;

import java.math.BigDecimal;
import java.math.BigInteger;

/** Bounded exact rationals and finite IEEE 754 approximations, one FCL number type. */
public final class FclNumbers {
    private static final BigInteger MAX = BigInteger.valueOf(Long.MAX_VALUE);
    private FclNumbers() {}

    public static final class Exact extends Number {
        private static final long serialVersionUID = 1L;
        private final long numerator;
        private final long denominator;
        private Exact(long numerator, long denominator) {
            this.numerator = numerator;
            this.denominator = denominator;
        }
        public long numerator() { return numerator; }
        public long denominator() { return denominator; }
        @Override public int intValue() { return (int) longValue(); }
        @Override public long longValue() { return numerator / denominator; }
        @Override public float floatValue() { return (float) doubleValue(); }
        @Override public double doubleValue() {
            return BigDecimal.valueOf(numerator).divide(BigDecimal.valueOf(denominator),
                    new java.math.MathContext(80)).doubleValue();
        }
        @Override public boolean equals(Object other) {
            return other instanceof Exact value && numerator == value.numerator && denominator == value.denominator;
        }
        @Override public int hashCode() { return 31 * Long.hashCode(numerator) + Long.hashCode(denominator); }
        @Override public String toString() {
            try {
                return BigDecimal.valueOf(numerator).divide(BigDecimal.valueOf(denominator))
                        .stripTrailingZeros().toPlainString();
            } catch (ArithmeticException repeating) {
                return numerator + "/" + denominator;
            }
        }
    }

    public static Number exact(long numerator, long denominator) {
        if (denominator == 0) throw new FclRuntimeException("Division by zero");
        if (numerator == 0) return 0L;
        if (denominator == 1) return numerator;
        if (denominator > 0 && numerator != Long.MIN_VALUE) {
            long a = Math.abs(numerator), b = denominator;
            while (b != 0) {
                long remainder = a % b;
                a = b;
                b = remainder;
            }
            long p = numerator / a, q = denominator / a;
            if (q == 1) return p;
            return new Exact(p, q);
        }
        return reduced(BigInteger.valueOf(numerator), BigInteger.valueOf(denominator));
    }

    private static Number reduced(BigInteger numerator, BigInteger denominator) {
        if (denominator.signum() == 0) throw new FclRuntimeException("Division by zero");
        if (numerator.signum() == 0) return 0L;
        if (denominator.signum() < 0) {
            numerator = numerator.negate();
            denominator = denominator.negate();
        }
        BigInteger gcd = numerator.gcd(denominator);
        numerator = numerator.divide(gcd);
        denominator = denominator.divide(gcd);
        if (numerator.bitLength() > 63 || denominator.compareTo(MAX) > 0) throw overflow();
        long p = numerator.longValue();
        long q = denominator.longValue();
        if (q == 1) return p;
        return new Exact(p, q);
    }

    public static Number decimal(String text) {
        // Bound temporary decimal allocation, including JSON exponents.
        if (text.length() > 4096) throw new FclRuntimeException("Number literal exceeds resource limit");
        try {
            BigDecimal value = new BigDecimal(text).stripTrailingZeros();
            if (Math.abs((long) value.scale()) > 4096) throw overflow();
            BigInteger p = value.unscaledValue();
            int scale = value.scale();
            return scale < 0 ? reduced(p.multiply(BigInteger.TEN.pow(-scale)), BigInteger.ONE)
                    : reduced(p, BigInteger.TEN.pow(scale));
        } catch (NumberFormatException invalid) {
            throw new FclRuntimeException("Invalid number: " + text);
        }
    }

    public static boolean approximate(Number value) { return value instanceof Double || value instanceof Float; }
    public static double finite(double value) {
        if (!Double.isFinite(value)) throw new FclRuntimeException("InvalidNumber", "Number must be finite");
        return value;
    }
    public static Number checked(Number value) {
        if (value instanceof Double) {
            finite(value.doubleValue());
            return value;
        }
        if (value instanceof Float) return finite(value.doubleValue());
        if (value instanceof Exact || value instanceof Long) return value;
        if (value instanceof BigInteger integer) return reduced(integer, BigInteger.ONE);
        if (value instanceof BigDecimal decimal) return decimal(decimal.toString());
        if (value instanceof Byte || value instanceof Short || value instanceof Integer) return value.longValue();
        return decimal(value.toString());
    }
    private static long p(Number value) { return value instanceof Exact exact ? exact.numerator : checked(value).longValue(); }
    private static long q(Number value) { return value instanceof Exact exact ? exact.denominator : 1L; }
    private static BigInteger big(long value) { return BigInteger.valueOf(value); }
    public static FclRuntimeException overflow() { return new FclRuntimeException("NumericOverflow", "Number overflow"); }

    public static Number arithmetic(Number left, Number right, String operator) {
        left = checked(left);
        right = checked(right);
        if (approximate(left) || approximate(right)) return approximateArithmetic(left, right, operator);
        long a = p(left), b = p(right), c = q(left), d = q(right);
        if ((operator.equals("/") || operator.equals("%")) && b == 0) throw new FclRuntimeException("Division by zero");
        if (c == 1 && d == 1) {
            try {
                return switch (operator) {
                    case "+" -> Math.addExact(a, b);
                    case "-" -> Math.subtractExact(a, b);
                    case "*" -> Math.multiplyExact(a, b);
                    case "%" -> a % b;
                    case "/" -> exact(a, b);
                    default -> throw new IllegalArgumentException(operator);
                };
            } catch (ArithmeticException failure) { throw overflow(); }
        }
        try {
            long numerator;
            long denominator;
            switch (operator) {
                case "+" -> {
                    numerator = Math.addExact(Math.multiplyExact(a, d), Math.multiplyExact(b, c));
                    denominator = Math.multiplyExact(c, d);
                }
                case "-" -> {
                    numerator = Math.subtractExact(Math.multiplyExact(a, d), Math.multiplyExact(b, c));
                    denominator = Math.multiplyExact(c, d);
                }
                case "*" -> {
                    numerator = Math.multiplyExact(a, b);
                    denominator = Math.multiplyExact(c, d);
                }
                case "/" -> {
                    numerator = Math.multiplyExact(a, d);
                    denominator = Math.multiplyExact(c, b);
                }
                default -> { return rationalOperation(a, c, b, d, operator); }
            }
            return exact(numerator, denominator);
        } catch (ArithmeticException intermediateOverflow) {
            return rationalOperation(a, c, b, d, operator);
        }
    }

    private static Number approximateArithmetic(Number left, Number right, String operator) {
        if (approximate(left) && approximate(right)) {
            double a = left.doubleValue();
            double b = right.doubleValue();
            if ((operator.equals("/") || operator.equals("%")) && b == 0)
                throw new FclRuntimeException("Division by zero");
            return finite(switch (operator) {
                case "+" -> a + b;
                case "-" -> a - b;
                case "*" -> a * b;
                case "/" -> a / b;
                case "%" -> a % b;
                default -> throw new IllegalArgumentException(operator);
            });
        }
        // Round the mixed result once, preserving cancellation of large exact operands.
        BigInteger[] a = ratio(left);
        BigInteger[] b = ratio(right);
        if ((operator.equals("/") || operator.equals("%")) && b[0].signum() == 0)
            throw new FclRuntimeException("Division by zero");
        BigInteger ad = a[0].multiply(b[1]);
        BigInteger bc = b[0].multiply(a[1]);
        BigInteger denominator = a[1].multiply(b[1]);
        BigInteger numerator;
        switch (operator) {
            case "+" -> numerator = ad.add(bc);
            case "-" -> numerator = ad.subtract(bc);
            case "*" -> numerator = a[0].multiply(b[0]);
            case "/" -> {
                numerator = ad;
                denominator = bc;
            }
            case "%" -> numerator = ad.subtract(ad.divide(bc).multiply(bc));
            default -> throw new IllegalArgumentException(operator);
        }
        return finite(new BigDecimal(numerator).divide(new BigDecimal(denominator),
                new java.math.MathContext(800)).doubleValue());
    }

    private static Number rationalOperation(long a, long c, long b, long d, String operator) {
        BigInteger ad = big(a).multiply(big(d)), bc = big(b).multiply(big(c));
        return switch (operator) {
            case "+" -> reduced(ad.add(bc), big(c).multiply(big(d)));
            case "-" -> reduced(ad.subtract(bc), big(c).multiply(big(d)));
            case "*" -> reduced(big(a).multiply(big(b)), big(c).multiply(big(d)));
            case "/" -> reduced(ad, bc);
            case "%" -> reduced(ad.subtract(ad.divide(bc).multiply(bc)), big(c).multiply(big(d)));
            default -> throw new IllegalArgumentException(operator);
        };
    }

    public static Number negate(Number value) {
        value = checked(value);
        if (approximate(value)) return finite(-value.doubleValue());
        long numerator = p(value);
        if (numerator == Long.MIN_VALUE) throw overflow();
        if (q(value) == 1) return -numerator;
        return new Exact(-numerator, q(value));
    }

    public static int compare(Number left, Number right) {
        left = checked(left);
        right = checked(right);
        if (!approximate(left) && !approximate(right)) {
            if (q(left) == 1 && q(right) == 1) return Long.compare(p(left), p(right));
            try { return Long.compare(Math.multiplyExact(p(left), q(right)), Math.multiplyExact(p(right), q(left))); }
            catch (ArithmeticException overflow) {
                return big(p(left)).multiply(big(q(right))).compareTo(big(p(right)).multiply(big(q(left))));
            }
        }
        BigInteger[] a = ratio(left), b = ratio(right);
        return a[0].multiply(b[1]).compareTo(b[0].multiply(a[1]));
    }

    private static BigInteger[] ratio(Number value) {
        if (!approximate(value)) return new BigInteger[]{big(p(value)), big(q(value))};
        long bits = Double.doubleToRawLongBits(finite(value.doubleValue()));
        int exponent = (int) ((bits >>> 52) & 0x7ff);
        long significand = bits & 0x000fffffffffffffL;
        if (exponent != 0) significand |= 1L << 52;
        BigInteger numerator = big(significand);
        if (bits < 0) numerator = numerator.negate();
        int shift = exponent == 0 ? -1074 : exponent - 1075;
        if (shift >= 0) return new BigInteger[]{numerator.shiftLeft(shift), BigInteger.ONE};
        return new BigInteger[]{numerator, BigInteger.ONE.shiftLeft(-shift)};
    }

    public static long integer(Number value) {
        value = checked(value);
        if (value instanceof Exact) throw new FclRuntimeException("Number must be an integer");
        if (approximate(value)) {
            double d = value.doubleValue();
            if (d != Math.rint(d) || compare(value, Long.MIN_VALUE) < 0 || compare(value, Long.MAX_VALUE) > 0)
                throw new FclRuntimeException("Number must be a 64-bit integer");
        }
        return value.longValue();
    }

    public static Number key(Number value) {
        value = checked(value);
        if (!approximate(value)) return value;
        BigInteger[] parts = ratio(value);
        try { return reduced(parts[0], parts[1]); }
        catch (FclRuntimeException outsideBoundedRational) { return value; }
    }

    public static Number sqrt(Number value) {
        value = checked(value);
        if (compare(value, 0L) < 0) throw new FclRuntimeException("sqrt requires a non-negative number");
        if (!approximate(value)) {
            long a = big(p(value)).sqrt().longValue(), b = big(q(value)).sqrt().longValue();
            if (a * a == p(value) && b * b == q(value)) return exact(a, b);
        }
        return finite(Math.sqrt(value.doubleValue()));
    }

    public static Number round(Number value, String mode) {
        value = checked(value);
        if (approximate(value)) {
            double d = value.doubleValue();
            double rounded = switch (mode) { case "floor" -> Math.floor(d); case "ceil" -> Math.ceil(d); default -> d - Math.floor(d) >= 0.5 ? Math.floor(d) + 1 : Math.floor(d); };
            return integer(rounded);
        }
        long a = p(value), b = q(value), whole = a / b, remainder = a % b;
        return switch (mode) {
            case "floor" -> remainder < 0 ? Math.subtractExact(whole, 1) : whole;
            case "ceil" -> remainder > 0 ? Math.addExact(whole, 1) : whole;
            default -> compare(exact(remainder, b), exact(1, 2)) >= 0 ? Math.addExact(whole, 1)
                    : compare(exact(remainder, b), exact(-1, 2)) < 0 ? Math.subtractExact(whole, 1) : whole;
        };
    }

    public static Number pow(Number value, Number exponent) {
        value = checked(value);
        exponent = checked(exponent);
        if (!approximate(value) && !approximate(exponent) && q(exponent) == 1) {
            long power = p(exponent);
            // Results outside this bound either overflow or have the bases 0, 1, -1.
            if (power == 0) return 1L;
            if (compare(value, 1L) == 0) return 1L;
            if (compare(value, -1L) == 0) return (power & 1) == 0 ? 1L : -1L;
            if (compare(value, 0L) == 0) {
                if (power < 0) throw new FclRuntimeException("Division by zero");
                return 0L;
            }
            if (power < -63 || power > 63) throw overflow();
            int n = (int) Math.abs(power);
            return power < 0 ? reduced(big(q(value)).pow(n), big(p(value)).pow(n))
                    : reduced(big(p(value)).pow(n), big(q(value)).pow(n));
        }
        if (compare(value, 0L) == 0 && compare(exponent, 0L) < 0)
            throw new FclRuntimeException("Division by zero");
        if (!approximate(exponent)) {
            long numerator = p(exponent);
            long degree = q(exponent);
            boolean negativeBase = compare(value, 0L) < 0;
            if (negativeBase && (degree & 1) == 0)
                throw new FclRuntimeException("NumericDomain", "Negative base requires an odd root degree");
            if (!approximate(value)) {
                BigInteger rootNumerator = exactRoot(big(p(value)).abs(), degree);
                BigInteger rootDenominator = exactRoot(big(q(value)), degree);
                if (rootNumerator != null && rootDenominator != null) {
                    if (negativeBase) rootNumerator = rootNumerator.negate();
                    return pow(reduced(rootNumerator, rootDenominator), numerator);
                }
            }
            double base = value.doubleValue();
            double result = Math.pow(Math.abs(base), exponent.doubleValue());
            if (Double.doubleToRawLongBits(base) < 0 && (degree & 1) != 0 && (numerator & 1) != 0)
                result = -result;
            return finite(result);
        }
        // Approximate exponents retain Math.pow semantics, without rational inference.
        double result = Math.pow(value.doubleValue(), exponent.doubleValue());
        if (Double.isNaN(result))
            throw new FclRuntimeException("NumericDomain", "Power is undefined in the real numbers");
        return finite(result);
    }

    /** Returns a nonnegative perfect root, or null. Input magnitudes have at most 64 bits. */
    private static BigInteger exactRoot(BigInteger magnitude, long degree) {
        if (degree == 1 || magnitude.compareTo(BigInteger.ONE) <= 0) return magnitude;
        // For a magnitude <= 2^63, a nontrivial integer root has degree <= 63.
        if (degree > 63) return null;
        int n = (int) degree;
        long low = 1;
        long high = 1L << ((magnitude.bitLength() + n - 1) / n);
        while (low <= high) {
            long middle = low + (high - low) / 2;
            // n <= 63 and the candidate has <= 33 bits. No exponent-sized allocation.
            int comparison = big(middle).pow(n).compareTo(magnitude);
            if (comparison == 0) return big(middle);
            if (comparison < 0) low = middle + 1;
            else high = middle - 1;
        }
        return null;
    }
}
