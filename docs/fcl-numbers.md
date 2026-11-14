# FCL numbers

FCL exposes a single `number` value type. Java extensions receive `Number` instances.
Use `FclNumbers.integer(value)` for integer API parameters. `Number.longValue()` truncates
fractions and must only be used when truncation is intentional. Use `FclNumbers.arithmetic`,
`compare`, `negate`, `sqrt`, `pow` and `round` to preserve FCL semantics.

## Representation and arithmetic

Exact integers use `Long` as the denominator-1 fast path. Non-integral exact numbers use
immutable `FclNumbers.Exact`, a reduced pair of signed 64-bit numerator and positive signed
64-bit denominator. Zero is always the integer 0. No arbitrary precision value enters a scope
or typed persisted value. Temporary `BigInteger` arithmetic handles intermediate overflow,
reduction and exact comparison. Ordinary integer addition, subtraction and multiplication
use checked native arithmetic. Decimal parsing has a 4096-character and decimal-scale limit.
For a reduced rational base other than 0, 1 or -1, an integer power with absolute
exponent greater than 63 necessarily exceeds the bounded representation and fails immediately.

Division is exact. Remainder is `a - trunc(a / b) * b`, computed before the final range check.
Exact overflow raises `NumericOverflow` with `Number overflow`. Division by zero raises a
runtime error. Negating the minimum signed integer overflows. Its negative decimal spelling
is accepted directly by the compiler.

Finite `Double` values represent approximations. A mixed arithmetic result stays approximate.
A mixed comparison converts the actual IEEE 754 value into a temporary exact fraction.
Consequently approximate 0.1 is greater than exact decimal 0.1. Equality has no tolerance. Numeric values inside arrays, maps and object fields follow the same
comparison rules. Numeric map keys canonicalize equal exact and binary values to the same key.
NaN and infinities are rejected at numeric and extension boundaries and when restoring values.
Approximation underflow follows IEEE 754. Exact computations never fall back to floating point.

Square roots of rational perfect squares, integer powers, rational powers, absolute values,
minima, maxima and exact rounding preserve exact results when applicable. Round uses the nearest
integer with ties toward positive infinity. Floor and ceil return exact integers within range.

### Real rational powers

For an exact reduced exponent `p/q`, `math.pow` takes the real `q`th root followed by the
integer power `p`. A negative base requires odd `q`. The result is negative exactly when the
base is negative and `p` is odd. Negative exponents take reciprocals. A zero base with a negative
exponent raises `Division by zero`. Zero exponents, including `0^0`, evaluate to 1.
Negative bases with even root degrees raise `NumericDomain`.

If the exact base's numerator and denominator both have perfect `q`th roots, the result uses
bounded exact arithmetic, including its existing overflow rules. Otherwise the result is a
finite approximation computed from the positive magnitude, with the sign applied from `p`.
For example, `math.pow(-8, 1/3)` is -2, `math.pow(-8, 2/3)` is 4 and
`math.pow(-8, -1/3)` is -1/2. `math.pow(-9, 1/3)` is approximate.

Perfect-root detection only examines input magnitudes up to `2^63`. Magnitudes 0 and 1 are
handled directly. Root degrees above 63 immediately skip the perfect-root search for larger
magnitudes. Smaller degrees use bounded binary search and bounded temporary integer powers.
The amount of work never scales with an arbitrary 64-bit root degree.

Approximate bases remain approximate. Approximate exponents retain finite `Math.pow` semantics,
without inference of a rational denominator. Thus an approximate exponent near 1/3 on a
negative base raises `NumericDomain`. Non-finite results raise the existing numeric error.

## Display and JSON

Exact integers display as decimal integers. Exact fractions with terminating decimal expansions
display as decimals. Other fractions display as `p/q`. REPL containers containing fractions use
compact FCL display syntax. Persistence before and after restart uses the same display rules.

`util.toJson` and `util.fromJson` preserve fractions and approximation identity recursively.
Plain JSON decimal tokens parse exactly and reject values outside the bounded rational range.
Fractions use `{"$cilexec.number":["rational","p","q"]}`. Approximate values use
`{"$cilexec.number":["approximate","hexadecimal IEEE value"]}`. These reserved forms are
validated during parsing. Maps with reserved keys or non-string keys use the escaped
`{"$cilexec.map":[[key,value],...]}` form so ordinary user maps round-trip without collisions.
External consumers must understand these tags when exchanging non-integral or approximate values.

Reserved encodings are strict. A reserved object contains exactly one marker property. The
number marker value is an array with a string tag and exactly three elements for `rational`
or two for `approximate`. Rational components are canonical decimal integer strings within
signed 64-bit range, with no leading plus sign, leading zeroes or negative zero. The denominator
must be positive and the pair must already be coprime. Zero is accepted only as `0/1`.
Canonical denominator-1 rational tags remain accepted for compatibility, although the encoder
writes integers as ordinary JSON numbers. Approximate payloads must be strings identical to
`Double.toHexString` for a finite value, including the encoding of signed zero. Decimal strings,
non-finite values, unknown tags, extra elements and incorrect JSON types raise FCL errors.

The map marker value must be an array of two-element entry arrays. Both JSON escaped-map and
typed continuation-map decoders normalize numeric keys using the same rule as FCL map literals.
Equal exact and approximate keys collide, with the last inserted value winning. Numerically
distinct values such as exact decimal 0.1 and approximate binary 0.1 remain distinct keys.
String keys and other nonnumeric keys keep their existing behavior.

All finite numeric encodings emitted by the existing encoder satisfy these checks. Raw
noncanonical inputs previously accepted by the permissive JSON decoder now fail explicitly.
The typed continuation rational reader keeps its existing compatibility behavior. No language,
program-format, continuation-format, or release-version change is required for these fixes.

## Persistence compatibility

The unreleased 0.0.5 format-5 codecs add a rational literal tag (FCLB tag 7) and a typed
`rational` value containing decimal-string `numerator` and `denominator`. Existing `long`
and finite `double` tags remain readable without rounding integer values. Existing finite
floating constants retain their stored binary value and are treated as approximations.
Already compiled programs must be recompiled from source to obtain exact decimal literals.
Newly compiled program identities use the language revision `fcl-0.0.5+numbers.1`, so the
program repository cannot return old bytecode for the same submitted source. Function-body
cache keys also include the new numeric semantics. Legacy `fcl-0.0.5` packages remain linkable
within the same release and retain the numeric values stored in their old bytecode.

Legacy `bigint` values within signed 64-bit range normalize to exact integers. Out-of-range
legacy arbitrary precision values fail with an explicit `Number overflow`. Old runtimes cannot
read the new rational tags. Updated artifacts and persisted rational values require this numeric
implementation. The release version, schema version and outer format-5 number remain unchanged.
This additive encoding revision is a reader compatibility change within the unreleased version.

PostgreSQL authoritative scope values, full continuation frames, objects, pending call results,
wait payloads, IPC payloads and swap values use the typed continuation codec. The schema stores
these payloads as existing JSON/text fields and requires no migration. Transaction and slice
boundaries continue to use the existing execution path. Codec tests restore after every step,
including function calls and failed assignments. Live PostgreSQL crash testing is a separate
opt-in integration gate.
