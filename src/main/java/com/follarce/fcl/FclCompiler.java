package com.follarce.fcl;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Compiles structured FCL source into statement-addressable instructions. */
public final class FclCompiler {
    private static final int MAX_SYNTACTIC_NESTING = 256;
    private static final int MAX_OPERATOR_CHAIN = 256;
    private static final java.util.regex.Pattern SIMPLE_IDENTIFIER =
            java.util.regex.Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final java.util.Set<String> RESERVED_WORDS = java.util.Set.of(
            "func", "if", "else", "while", "break", "continue", "return",
            "import", "include", "as", "and", "or", "not", "public", "private",
            "true", "false", "null", "class", "extends", "new", "this", "super", "link",
            "try", "catch", "volatile", "persistent");
    /** Qualified names treated as the language-level memory.destroy operation. */
    private static final java.util.Set<String> DESTROY_FUNCTIONS = java.util.Set.of(
            "memory.destroy");
    private static final java.util.Set<String> RESERVED_MEMBER_ROOTS = java.util.Set.of(
            "effect", "io", "memory", "file", "process", "system", "package", "env", "path");
    public FclProgram compile(String source) {
        Objects.requireNonNull(source, "source");
        return new Parser(source, new Lexer(source).scan(), null).compile();
    }

    /** Persistent, non-authoritative cache of compiled ordinary function bodies. */
    public interface FunctionBodyCache {
        Optional<byte[]> find(String structuralSha256);
        void save(String structuralSha256, byte[] compiledBody);
    }

    public FclProgram compile(String source, FunctionBodyCache cache) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(cache, "cache");
        return new Parser(source, new Lexer(source).scan(), cache).compile();
    }

    private enum Type {
        IDENTIFIER, NUMBER, STRING,
        LEFT_PAREN, RIGHT_PAREN, LEFT_BRACKET, RIGHT_BRACKET,
        LEFT_BRACE, RIGHT_BRACE, COMMA, COLON, DOT,
        PLUS, PLUS_PLUS, MINUS, MINUS_MINUS, STAR, SLASH, PERCENT, HASH,
        BANG, BANG_EQUAL, EQUAL, EQUAL_EQUAL,
        LESS, LESS_EQUAL, GREATER, GREATER_EQUAL,
        AND, OR, SEMICOLON, NEWLINE, EOF
    }

    private record Token(Type type, String text, Object literal, int line, int column) {}

    private static final class Lexer {
        private final String source;
        private final List<Token> tokens = new ArrayList<>();
        private int start;
        private int current;
        private int line = 1;
        private int column = 1;
        private int startColumn = 1;
        private int delimiterDepth;

        private Lexer(String source) {
            this.source = source;
        }

        private List<Token> scan() {
            while (!atEnd()) {
                start = current;
                startColumn = column;
                scanToken();
            }
            tokens.add(new Token(Type.EOF, "", null, line, column));
            return List.copyOf(tokens);
        }

        private void scanToken() {
            char character = advance();
            switch (character) {
                case ' ', '\t', '\f' -> { }
                case '\r' -> {
                    if (peek() == '\n') advance();
                    newline();
                }
                case '\n' -> newline();
                case '(' -> add(Type.LEFT_PAREN);
                case ')' -> add(Type.RIGHT_PAREN);
                case '[' -> add(Type.LEFT_BRACKET);
                case ']' -> add(Type.RIGHT_BRACKET);
                case '{' -> add(Type.LEFT_BRACE);
                case '}' -> add(Type.RIGHT_BRACE);
                case ',' -> add(Type.COMMA);
                case ':' -> add(Type.COLON);
                case '.' -> add(Type.DOT);
                case '+' -> add(match('+') ? Type.PLUS_PLUS : Type.PLUS);
                case '-' -> add(match('-') ? Type.MINUS_MINUS : Type.MINUS);
                case '*' -> add(Type.STAR);
                case '%' -> add(Type.PERCENT);
                case ';' -> add(Type.SEMICOLON);
                case '!' -> add(match('=') ? Type.BANG_EQUAL : Type.BANG);
                case '=' -> add(match('=') ? Type.EQUAL_EQUAL : Type.EQUAL);
                case '<' -> add(match('=') ? Type.LESS_EQUAL : Type.LESS);
                case '>' -> add(match('=') ? Type.GREATER_EQUAL : Type.GREATER);
                case '&' -> {
                    if (!match('&')) error("Expected '&' after '&'");
                    add(Type.AND);
                }
                case '|' -> {
                    if (!match('|')) error("Expected '|' after '|'");
                    add(Type.OR);
                }
                case '/' -> {
                    if (match('/')) skipComment();
                    else add(Type.SLASH);
                }
                case '#' -> add(Type.HASH);
                case '"' -> string();
                default -> {
                    if (digit(character)) number();
                    else if (identifierStart(character)) identifier();
                    else error("Unexpected character '" + character + "'");
                }
            }
        }

        private void identifier() {
            while (identifierPart(peek())) advance();
            while (peek() == '.' && identifierStart(peekNext())) {
                advance();
                while (identifierPart(peek())) advance();
            }
            add(Type.IDENTIFIER);
        }

        private void number() {
            if (qualifiedHashIdentifier()) {
                add(Type.IDENTIFIER);
                return;
            }
            while (digit(peek())) advance();
            if (peek() == '.' && digit(peekNext())) {
                advance();
                while (digit(peek())) advance();
            }
            String text = source.substring(start, current);
            if (text.length() > 4096) error("Number literal exceeds resource limit");
            try {
                if (new java.math.BigDecimal(text).compareTo(new java.math.BigDecimal("9223372036854775808")) == 0) {
                    // Only unary minus may consume this magnitude, producing Long.MIN_VALUE.
                    add(Type.NUMBER, java.math.BigInteger.ONE.shiftLeft(63));
                } else {
                    add(Type.NUMBER, FclNumbers.decimal(text));
                }
            } catch (FclRuntimeException failure) {
                error("Number literal out of range: " + failure.getMessage());
            } catch (NumberFormatException failure) {
                error("Invalid number '" + text + "'");
            }
        }

        private boolean qualifiedHashIdentifier() {
            int hashEnd = start + 64;
            if (hashEnd + 1 >= source.length() || source.charAt(hashEnd) != '.'
                    || !identifierStart(source.charAt(hashEnd + 1))) return false;
            for (int index = start; index < hashEnd; index++) {
                char value = source.charAt(index);
                if (!(digit(value) || value >= 'a' && value <= 'f'
                        || value >= 'A' && value <= 'F')) return false;
            }
            while (current < hashEnd) advance();
            advance();
            while (identifierPart(peek())) advance();
            while (peek() == '.' && identifierStart(peekNext())) {
                advance();
                while (identifierPart(peek())) advance();
            }
            return true;
        }

        private void string() {
            StringBuilder value = new StringBuilder();
            while (!atEnd() && peek() != '"') {
                char character = advance();
                if (character == '\r') {
                    if (peek() == '\n') advance();
                    line++;
                    column = 1;
                    value.append('\n');
                    continue;
                }
                if (character == '\n') {
                    line++;
                    column = 1;
                    value.append(character);
                    continue;
                }
                if (character != '\\') {
                    value.append(character);
                    continue;
                }
                if (atEnd()) error("Unterminated string escape");
                char escaped = advance();
                value.append(switch (escaped) {
                    case 'n' -> '\n';
                    case 'r' -> '\r';
                    case 't' -> '\t';
                    case '"' -> '"';
                    case '\\' -> '\\';
                    default -> {
                        error("Unknown escape sequence '\\" + escaped + "'");
                        throw new AssertionError("unreachable");
                    }
                });
            }
            if (atEnd()) error("Unterminated string literal");
            advance();
            add(Type.STRING, value.toString());
        }

        private void skipComment() {
            while (!atEnd() && peek() != '\n' && peek() != '\r') advance();
        }

        private void newline() {
            tokens.add(new Token(Type.NEWLINE, "\n", null, line, startColumn));
            line++;
            column = 1;
        }

        private char advance() {
            char value = source.charAt(current++);
            column++;
            return value;
        }

        private boolean match(char expected) {
            if (atEnd() || source.charAt(current) != expected) return false;
            current++;
            column++;
            return true;
        }

        private char peek() {
            return atEnd() ? '\0' : source.charAt(current);
        }

        private char peekNext() {
            return current + 1 >= source.length() ? '\0' : source.charAt(current + 1);
        }

        private boolean atEnd() {
            return current >= source.length();
        }

        private void add(Type type) {
            add(type, null);
        }

        private void add(Type type, Object literal) {
            if (type == Type.LEFT_PAREN || type == Type.LEFT_BRACKET
                    || type == Type.LEFT_BRACE) {
                if (++delimiterDepth > MAX_SYNTACTIC_NESTING) {
                    error("FCL nesting exceeds " + MAX_SYNTACTIC_NESTING + " levels");
                }
            } else if ((type == Type.RIGHT_PAREN || type == Type.RIGHT_BRACKET
                    || type == Type.RIGHT_BRACE) && delimiterDepth > 0) {
                delimiterDepth--;
            }
            tokens.add(new Token(type, source.substring(start, current), literal,
                    line, startColumn));
        }

        private void error(String message) {
            throw new FclCompileException(message, line, startColumn);
        }

        private static boolean digit(char value) {
            return value >= '0' && value <= '9';
        }

        private static boolean identifierStart(char value) {
            return value == '_' || value >= 'a' && value <= 'z'
                    || value >= 'A' && value <= 'Z';
        }

        private static boolean identifierPart(char value) {
            return identifierStart(value) || digit(value);
        }
    }

    private static final class Parser {
        private final String source;
        private final List<Token> tokens;
        private final FunctionBodyCache cache;
        private final FclProgramCodec bodyCodec = new FclProgramCodec();
        private final List<FclInstruction> instructions = new ArrayList<>();
        private final Map<String, FclProgram.Function> functions = new LinkedHashMap<>();
        private final Map<String, FclProgram.ClassDefinition> classes = new LinkedHashMap<>();
        private int current;
        private long expressionId = 1;

        private Parser(String source, List<Token> tokens, FunctionBodyCache cache) {
            this.source = source;
            this.tokens = tokens;
            this.cache = cache;
        }

        private FclProgram compile() {
            skipSeparators();
            while (!check(Type.EOF)) {
                statement(true, 0, 0);
                skipSeparators();
            }
            validateInheritance();
            return new FclProgram(instructions, functions, classes, source);
        }

        private void statement(boolean topLevel, int loopDepth, int functionDepth) {
            Token start = peek();
            if (word("class")) {
                if (!topLevel || functionDepth != 0) fail(start, "Classes may only be declared at top level");
                classDefinition(start, FclProgram.Access.PUBLIC);
                return;
            }
            if (word("func")) {
                if (!topLevel || functionDepth != 0) {
                    fail(start, "Functions may only be declared at top level");
                }
                function(start, true);
                return;
            }
            if (word("volatile")) {
                if (!topLevel || functionDepth != 0) fail(start, "Volatile functions must be top-level");
                Token keyword = consume(Type.IDENTIFIER, "Expected 'func' after volatile");
                if (!keyword.text().equals("func")) fail(keyword, "Expected 'func' after volatile");
                function(start, true, true, false);
                return;
            }
            if (word("persistent")) {
                if (!topLevel || functionDepth != 0) fail(start, "Persistent functions must be top-level");
                Token keyword = consume(Type.IDENTIFIER, "Expected 'func' after persistent");
                if (!keyword.text().equals("func")) fail(keyword, "Expected 'func' after persistent");
                function(start, true, false, true);
                return;
            }
            if (word("public") || word("private")) {
                boolean publicBinding = previous().text().equals("public");
                if (word("class")) {
                    if (!topLevel || functionDepth != 0) fail(start, "Classes may only be declared at top level");
                    classDefinition(start, publicBinding ? FclProgram.Access.PUBLIC : FclProgram.Access.PRIVATE);
                    return;
                }
                if (!topLevel || functionDepth != 0) {
                    fail(start, "Functions may only be declared at top level");
                }
                Token function = consume(Type.IDENTIFIER, "Expected 'func' after visibility modifier");
                if (!function.text().equals("func")) fail(function,
                        "Expected 'func' after visibility modifier");
                function(start, publicBinding);
                return;
            }
            if (word("if")) {
                conditional(start, loopDepth, functionDepth);
                return;
            }
            if (word("while")) {
                loop(start, loopDepth, functionDepth);
                return;
            }
            if (word("try")) {
                tryCatch(start, loopDepth, functionDepth);
                return;
            }
            if (word("break")) {
                if (loopDepth == 0) fail(start, "break is only valid inside while");
                instructions.add(new FclInstruction.Break(start.line()));
                finishSimple();
                return;
            }
            if (word("continue")) {
                if (loopDepth == 0) fail(start, "continue is only valid inside while");
                instructions.add(new FclInstruction.Continue(start.line()));
                finishSimple();
                return;
            }
            if (word("return")) {
                FclExpression value = atStatementEnd()
                        ? literal(null) : expression();
                instructions.add(new FclInstruction.Return(start.line(), value, false));
                finishSimple();
                return;
            }
            if (word("import")) {
                if (!topLevel) fail(start, "import/include must be at the top level");
                importInstruction(start);
                return;
            }
            if (word("include")) {
                if (!topLevel) fail(start, "import/include must be at the top level");
                includeInstruction(start);
                return;
            }
            assignmentOrExpression(start);
        }

        private void function(Token start, boolean publicBinding) {
            function(start, publicBinding, false, false);
        }

        private void function(Token start, boolean publicBinding, boolean volatileFunction,
                              boolean persistentFunction) {
            Token name = consume(Type.IDENTIFIER, "Expected function name");
            requireBindableIdentifier(name, "Function name");
            if (functions.containsKey(name.text())) {
                fail(name, "Function is already declared: " + name.text());
            }
            consume(Type.LEFT_PAREN, "Expected '(' after function name");
            List<String> parameters = new ArrayList<>();
            if (!check(Type.RIGHT_PAREN)) {
                do {
                    Token parameterToken = consume(Type.IDENTIFIER,
                            "Expected parameter name");
                    requireBindableIdentifier(parameterToken, "Parameter name");
                    String parameter = parameterToken.text();
                    if (parameters.contains(parameter)) {
                        fail(previous(), "Duplicate parameter: " + parameter);
                    }
                    parameters.add(parameter);
                } while (match(Type.COMMA));
            }
            consume(Type.RIGHT_PAREN, "Expected ')' after parameters");
            int declarationPointer = instructions.size();
            instructions.add(new FclInstruction.FunctionDeclaration(start.line(), name.text(),
                    parameters, -1, -1, publicBinding));
            openBlock("Expected '{' before function body");
            int bodyTarget = instructions.size();
            FunctionShape shape = cache == null ? null : functionShape(parameters);
            Optional<byte[]> cached = shape == null ? Optional.empty() : cache.find(shape.hash());
            if (cached.isPresent()) {
                FclProgram body = bodyCodec.fromBytes(cached.get(), FclProgramCodec.FORMAT_VERSION,
                        "function-cache:" + shape.hash());
                FclProgram.Function origin = body.function("_cache");
                if (origin == null || origin.parameters().size() != parameters.size()
                        || body.instructions().isEmpty()) {
                    throw new IllegalStateException("Invalid cached function body");
                }
                Map<String, String> rename = new LinkedHashMap<>();
                for (int index = 0; index < parameters.size(); index++) {
                    rename.put(origin.parameters().get(index),
                            shape.canonicalParameters().get(index));
                }
                for (FclInstruction instruction : body.instructions()) {
                    instructions.add(remapInstruction(instruction, rename,
                            bodyTarget, start.line()));
                }
                current = shape.closingToken() + 1;
            } else {
                block(0, 1);
                instructions.add(new FclInstruction.Return(start.line(), literal(null), true));
                if (shape != null) {
                    List<FclInstruction> relative = new ArrayList<>();
                    for (int index = bodyTarget; index < instructions.size(); index++) {
                        relative.add(remapInstruction(instructions.get(index), Map.of(),
                                -bodyTarget, -start.line()));
                    }
                    FclProgram.Function origin = new FclProgram.Function("_cache",
                            shape.canonicalParameters(), 0, relative.size());
                    FclProgram fragment = new FclProgram(relative,
                            Map.of("_cache", origin), "function-cache:" + shape.hash());
                    cache.save(shape.hash(), bodyCodec.toBytes(fragment));
                }
            }
            int endTarget = instructions.size();
            instructions.set(declarationPointer, new FclInstruction.FunctionDeclaration(
                    start.line(), name.text(), parameters, bodyTarget, endTarget, publicBinding));
            String storedName = volatileFunction ? FclProgram.Function.volatileName(name.text())
                    : persistentFunction ? FclProgram.Function.persistentName(name.text()) : name.text();
            functions.put(name.text(), new FclProgram.Function(storedName, parameters,
                    bodyTarget, endTarget, null, publicBinding, null));
        }

        private FunctionShape functionShape(List<String> parameters) {
            int end = current;
            int depth = 1;
            while (end < tokens.size() && depth > 0) {
                Type type = tokens.get(end).type();
                if (type == Type.LEFT_BRACE) depth++;
                else if (type == Type.RIGHT_BRACE) depth--;
                if (depth > 0) end++;
            }
            if (depth != 0) return null;
            List<Token> body = tokens.subList(current, end);
            StringBuilder structure = new StringBuilder("fcl-function-body-v3-rational/")
                    .append(parameters.size()).append('/');
            Map<String, String> canonical = new LinkedHashMap<>();
            for (int index = 0; index < body.size(); index++) {
                Token token = body.get(index);
                if (token.type() == Type.IDENTIFIER && parameters.contains(token.text())) {
                    if ((index > 0 && body.get(index - 1).type() == Type.DOT)
                            || (index > 0 && body.get(index - 1).text().equals("new"))
                            || (index + 1 < body.size()
                            && body.get(index + 1).type() == Type.COLON)) {
                        // Member names and bare map keys are literals, not parameter references.
                        structure.append("LITERAL_NAME:").append(token.text());
                        structure.append('|');
                        continue;
                    }
                    if (index + 1 < body.size()
                            && body.get(index + 1).type() == Type.LEFT_PAREN) return null;
                    canonical.computeIfAbsent(token.text(), ignored -> "_p" + canonical.size());
                    structure.append("PARAM:").append(canonical.get(token.text()));
                } else {
                    for (String parameter : parameters) {
                        if (token.type() == Type.IDENTIFIER
                                && token.text().startsWith(parameter + ".")) return null;
                    }
                    structure.append(token.type()).append(':').append(token.text().length())
                            .append(':').append(token.text());
                }
                structure.append('|');
            }
            for (String parameter : parameters) {
                canonical.computeIfAbsent(parameter, ignored -> "_p" + canonical.size());
            }
            try {
                byte[] digest = MessageDigest.getInstance("SHA-256")
                        .digest(structure.toString().getBytes(StandardCharsets.UTF_8));
                List<String> ordered = new ArrayList<>(canonical.keySet());
                return new FunctionShape(HexFormat.of().formatHex(digest), end,
                        List.copyOf(ordered));
            } catch (NoSuchAlgorithmException impossible) {
                throw new IllegalStateException(impossible);
            }
        }

        private FclExpression remapExpression(FclExpression expression,
                                              Map<String, String> rename) {
            if (expression instanceof FclExpression.Literal literal) {
                return new FclExpression.Literal(nextId(), literal.value());
            }
            if (expression instanceof FclExpression.Variable variable) {
                return new FclExpression.Variable(nextId(),
                        rename.getOrDefault(variable.name(), variable.name()));
            }
            if (expression instanceof FclExpression.Unary unary) {
                return new FclExpression.Unary(nextId(), unary.operator(),
                        remapExpression(unary.operand(), rename));
            }
            if (expression instanceof FclExpression.Binary binary) {
                return new FclExpression.Binary(nextId(), binary.operator(),
                        remapExpression(binary.left(), rename),
                        remapExpression(binary.right(), rename));
            }
            if (expression instanceof FclExpression.ArrayLiteral array) {
                return new FclExpression.ArrayLiteral(nextId(), array.elements().stream()
                        .map(element -> remapExpression(element, rename)).toList());
            }
            if (expression instanceof FclExpression.MapLiteral map) {
                return new FclExpression.MapLiteral(nextId(), map.entries().stream()
                        .map(entry -> new FclExpression.MapEntry(
                                remapExpression(entry.key(), rename),
                                remapExpression(entry.value(), rename))).toList());
            }
            if (expression instanceof FclExpression.Index index) {
                return new FclExpression.Index(nextId(), remapExpression(index.target(), rename),
                        remapExpression(index.index(), rename));
            }
            if (expression instanceof FclExpression.Member member) {
                return new FclExpression.Member(nextId(),
                        remapExpression(member.target(), rename), member.name());
            }
            if (expression instanceof FclExpression.Update update) {
                return new FclExpression.Update(nextId(),
                        rename.getOrDefault(update.variable(), update.variable()),
                        remapExpressions(update.indices(), rename), update.delta());
            }
            if (expression instanceof FclExpression.Call call) {
                return new FclExpression.Call(nextId(), call.name(),
                        remapExpressions(call.arguments(), rename));
            }
            if (expression instanceof FclExpression.MethodCall call) {
                return new FclExpression.MethodCall(nextId(),
                        remapExpression(call.target(), rename), call.name(),
                        remapExpressions(call.arguments(), rename));
            }
            if (expression instanceof FclExpression.DestroyTarget target) {
                return new FclExpression.DestroyTarget(nextId(), target.functionName(),
                        rename.getOrDefault(target.rootName(), target.rootName()),
                        remapExpressions(target.indices(), rename));
            }
            if (expression instanceof FclExpression.NewObject created) {
                return new FclExpression.NewObject(nextId(), created.className(),
                        remapExpressions(created.arguments(), rename));
            }
            if (expression instanceof FclExpression.SuperConstructor constructor) {
                return new FclExpression.SuperConstructor(nextId(),
                        remapExpressions(constructor.arguments(), rename));
            }
            throw new IllegalStateException("Unsupported cached expression type");
        }

        private List<FclExpression> remapExpressions(List<FclExpression> values,
                                                     Map<String, String> rename) {
            return values.stream().map(value -> remapExpression(value, rename)).toList();
        }

        private FclInstruction remapInstruction(FclInstruction value, Map<String, String> rename,
                                                int targetDelta, int lineDelta) {
            int line = value.line() + lineDelta;
            if (value instanceof FclInstruction.Assignment assignment) {
                return new FclInstruction.Assignment(line,
                        rename.getOrDefault(assignment.variable(), assignment.variable()),
                        remapExpressions(assignment.indices(), rename),
                        remapExpression(assignment.value(), rename));
            }
            if (value instanceof FclInstruction.Link link) {
                return new FclInstruction.Link(line,
                        rename.getOrDefault(link.target(), link.target()),
                        rename.getOrDefault(link.source(), link.source()));
            }
            if (value instanceof FclInstruction.Evaluation evaluation) {
                return new FclInstruction.Evaluation(line,
                        remapExpression(evaluation.expression(), rename));
            }
            if (value instanceof FclInstruction.Conditional conditional) {
                return new FclInstruction.Conditional(line,
                        remapExpression(conditional.condition(), rename),
                        conditional.falseTarget() + targetDelta,
                        conditional.endTarget() + targetDelta);
            }
            if (value instanceof FclInstruction.Loop loop) {
                return new FclInstruction.Loop(line, remapExpression(loop.condition(), rename),
                        loop.bodyTarget() + targetDelta, loop.endTarget() + targetDelta);
            }
            if (value instanceof FclInstruction.Break) return new FclInstruction.Break(line);
            if (value instanceof FclInstruction.Continue) return new FclInstruction.Continue(line);
            if (value instanceof FclInstruction.Update update) {
                return new FclInstruction.Update(line,
                        rename.getOrDefault(update.variable(), update.variable()),
                        remapExpressions(update.indices(), rename), update.delta());
            }
            if (value instanceof FclInstruction.Return returned) {
                return new FclInstruction.Return(line,
                        remapExpression(returned.value(), rename), returned.implicit());
            }
            if (value instanceof FclInstruction.TryStart started) {
                return new FclInstruction.TryStart(line,
                        started.catchTarget() + targetDelta,
                        started.catchEndTarget() + targetDelta,
                        rename.getOrDefault(started.catchVariable(), started.catchVariable()));
            }
            if (value instanceof FclInstruction.CatchEnter) {
                return new FclInstruction.CatchEnter(line);
            }
            if (value instanceof FclInstruction.CatchEnd) {
                return new FclInstruction.CatchEnd(line);
            }
            if (value instanceof FclInstruction.Jump jump) {
                return new FclInstruction.Jump(line, jump.target() + targetDelta);
            }
            throw new IllegalStateException("Unexpected declaration in a function body");
        }

        private record FunctionShape(String hash, int closingToken,
                                     List<String> canonicalParameters) { }

        private void classDefinition(Token start, FclProgram.Access access) {
            Token name = consume(Type.IDENTIFIER, "Expected class name");
            requireBindableIdentifier(name, "Class name");
            if (classes.containsKey(name.text())) fail(name, "Class is already declared: " + name.text());
            String parent = null;
            if (word("extends")) {
                Token parentName = consume(Type.IDENTIFIER, "Expected parent class name");
                requireBindableIdentifier(parentName, "Parent class name");
                parent = parentName.text();
            }
            openBlock("Expected '{' before class body");
            Map<String, FclProgram.Field> fields = new LinkedHashMap<>();
            Map<String, FclProgram.Method> methods = new LinkedHashMap<>();
            skipSeparators();
            while (!check(Type.RIGHT_BRACE) && !check(Type.EOF)) {
                FclProgram.Access memberAccess = FclProgram.Access.PUBLIC;
                if (word("public")) memberAccess = FclProgram.Access.PUBLIC;
                else if (word("private")) memberAccess = FclProgram.Access.PRIVATE;
                Token memberStart = peek();
                if (word("func")) {
                    classMethod(memberStart, name.text(), memberAccess, methods, false);
                } else if (word("init")) {
                    classMethod(memberStart, name.text(), memberAccess, methods, true);
                } else {
                    Token field = consume(Type.IDENTIFIER, "Expected class field or method");
                    requireBindableIdentifier(field, "Field name");
                    if (fields.containsKey(field.text())) fail(field, "Field is already declared: " + field.text());
                    consume(Type.EQUAL, "Expected '=' after class field name");
                    FclExpression value = expression();
                    finishSimple();
                    fields.put(field.text(), new FclProgram.Field(field.text(), memberAccess, value));
                }
                skipSeparators();
            }
            consume(Type.RIGHT_BRACE, "Expected '}' after class body");
            classes.put(name.text(), new FclProgram.ClassDefinition(name.text(), access, parent, fields, methods));
        }

        private void classMethod(Token start, String className, FclProgram.Access access,
                                 Map<String, FclProgram.Method> methods, boolean constructor) {
            Token name = constructor ? new Token(Type.IDENTIFIER, "init", null, start.line(), start.column())
                    : consume(Type.IDENTIFIER, "Expected method name");
            requireBindableIdentifier(name, "Method name");
            consume(Type.LEFT_PAREN, "Expected '(' after method name");
            List<String> parameters = new ArrayList<>();
            if (!check(Type.RIGHT_PAREN)) {
                do {
                    Token parameter = consume(Type.IDENTIFIER, "Expected parameter name");
                    requireBindableIdentifier(parameter, "Parameter name");
                    if (parameters.contains(parameter.text())) fail(parameter, "Duplicate parameter: " + parameter.text());
                    parameters.add(parameter.text());
                } while (match(Type.COMMA));
            }
            consume(Type.RIGHT_PAREN, "Expected ')' after parameters");
            String signature = name.text() + "/" + parameters.size();
            if (methods.containsKey(signature)) fail(name, "Method is already declared: " + signature);
            String functionKey = className + "." + signature;
            int declarationPointer = instructions.size();
            instructions.add(new FclInstruction.FunctionDeclaration(start.line(), functionKey, parameters,
                    -1, -1, access == FclProgram.Access.PUBLIC));
            openBlock("Expected '{' before method body");
            int bodyTarget = instructions.size();
            block(0, 1);
            instructions.add(new FclInstruction.Return(start.line(), literal(null), true));
            int endTarget = instructions.size();
            instructions.set(declarationPointer, new FclInstruction.FunctionDeclaration(start.line(), functionKey,
                    parameters, bodyTarget, endTarget, access == FclProgram.Access.PUBLIC));
            functions.put(functionKey, new FclProgram.Function(functionKey, parameters, bodyTarget,
                    endTarget, null, access == FclProgram.Access.PUBLIC, null));
            methods.put(signature, new FclProgram.Method(name.text(), parameters.size(), access, functionKey,
                    constructor));
        }

        private void validateInheritance() {
            for (FclProgram.ClassDefinition definition : classes.values()) {
                String parent = definition.parent();
                if (parent != null && !classes.containsKey(parent)) {
                    throw new FclCompileException("Parent class not found: " + parent, 1, 1);
                }
                java.util.HashSet<String> seen = new java.util.HashSet<>();
                String cursor = definition.name();
                while (cursor != null) {
                    if (!seen.add(cursor)) throw new FclCompileException(
                            "Inheritance cycle involving " + definition.name(), 1, 1);
                    FclProgram.ClassDefinition current = classes.get(cursor);
                    cursor = current == null ? null : current.parent();
                }
            }
        }

        private void conditional(Token start, int loopDepth, int functionDepth) {
            FclExpression condition = conditionExpression("if");
            int conditionalPointer = instructions.size();
            instructions.add(new FclInstruction.Conditional(start.line(), condition, -1, -1));
            openBlock("Expected '{' after if condition");
            block(loopDepth, functionDepth);
            skipSeparators();
            if (word("else")) {
                int jumpPointer = instructions.size();
                instructions.add(new FclInstruction.Jump(start.line(), -1));
                int falseTarget = instructions.size();
                skipSeparators();
                if (word("if")) {
                    conditional(start, loopDepth, functionDepth);
                } else {
                    openBlock("Expected '{' after else");
                    block(loopDepth, functionDepth);
                }
                int endTarget = instructions.size();
                instructions.set(conditionalPointer, new FclInstruction.Conditional(
                        start.line(), condition, falseTarget, endTarget));
                instructions.set(jumpPointer, new FclInstruction.Jump(start.line(), endTarget));
            } else {
                int endTarget = instructions.size();
                instructions.set(conditionalPointer, new FclInstruction.Conditional(
                        start.line(), condition, endTarget, endTarget));
            }
        }

        private void loop(Token start, int loopDepth, int functionDepth) {
            FclExpression condition = conditionExpression("while");
            int header = instructions.size();
            instructions.add(new FclInstruction.Loop(start.line(), condition, -1, -1));
            openBlock("Expected '{' after while condition");
            int bodyTarget = instructions.size();
            block(loopDepth + 1, functionDepth);
            instructions.add(new FclInstruction.Jump(start.line(), header));
            int endTarget = instructions.size();
            instructions.set(header, new FclInstruction.Loop(start.line(), condition,
                    bodyTarget, endTarget));
        }

        private void tryCatch(Token start, int loopDepth, int functionDepth) {
            int tryPointer = instructions.size();
            instructions.add(new FclInstruction.TryStart(start.line(), -1, -1, ""));
            openBlock("Expected '{' after try");
            block(loopDepth, functionDepth);
            int skipCatch = instructions.size();
            instructions.add(new FclInstruction.Jump(start.line(), -1));
            skipSeparators();
            if (!word("catch")) fail(peek(), "Expected catch after try block");
            consume(Type.LEFT_PAREN, "Expected '(' after catch");
            Token variable = consume(Type.IDENTIFIER, "Expected catch variable");
            requireBindableIdentifier(variable, "Catch variable");
            consume(Type.RIGHT_PAREN, "Expected ')' after catch variable");
            int catchTarget = instructions.size();
            instructions.add(new FclInstruction.CatchEnter(variable.line()));
            openBlock("Expected '{' after catch");
            block(loopDepth, functionDepth);
            instructions.add(new FclInstruction.CatchEnd(variable.line()));
            int endTarget = instructions.size();
            instructions.set(tryPointer, new FclInstruction.TryStart(start.line(), catchTarget,
                    endTarget, variable.text()));
            instructions.set(skipCatch, new FclInstruction.Jump(start.line(), endTarget));
        }

        private FclExpression conditionExpression(String keyword) {
            if (match(Type.LEFT_PAREN)) {
                FclExpression condition = expression();
                consume(Type.RIGHT_PAREN, "Expected ')' after " + keyword + " condition");
                return condition;
            }
            if (atStatementEnd() || check(Type.LEFT_BRACE)) {
                fail(peek(), "Expected " + keyword + " condition");
            }
            return expression();
        }

        private void block(int loopDepth, int functionDepth) {
            skipSeparators();
            while (!check(Type.RIGHT_BRACE) && !check(Type.EOF)) {
                statement(false, loopDepth, functionDepth);
                skipSeparators();
            }
            consume(Type.RIGHT_BRACE, "Expected '}' after block");
        }

        private void openBlock(String message) {
            skipSeparators();
            consume(Type.LEFT_BRACE, message);
        }

        private void importInstruction(Token start) {
            String target = String.valueOf(consume(Type.STRING,
                    "Expected quoted import target, for example: "
                            + "import \"<64-hex-sha256>\"").literal());
            String identity = target.endsWith(".*")
                    ? target.substring(0, target.length() - 2) : target;
            boolean packageHash = identity.matches("(?i)[0-9a-f]{64}");
            boolean sourceFile = !target.endsWith(".*") && target.toLowerCase(
                    java.util.Locale.ROOT).endsWith(".fcl");
            if (!packageHash && !sourceFile) {
                fail(previous(), "Import target must be a 64-character package database SHA-256 "
                        + "or a .fcl source path");
            }
            String alias = null;
            if (word("as")) {
                alias = String.valueOf(consume(Type.STRING,
                        "Expected quoted import alias, for example: as \"editor\"").literal());
                if (!simpleBindableIdentifier(alias)) {
                    fail(previous(), "Import alias must be a simple identifier");
                }
            }
            instructions.add(new FclInstruction.Import(start.line(), target, alias,
                    target.endsWith(".*")));
            finishSimple();
        }

        private void includeInstruction(Token start) {
            String target = directiveTarget("include target");
            instructions.add(new FclInstruction.Include(start.line(), target));
            finishSimple();
        }

        private String directiveTarget(String description) {
            if (match(Type.STRING)) return String.valueOf(previous().literal());
            Token target = consume(Type.IDENTIFIER, "Expected " + description);
            String value = target.text();
            if (match(Type.DOT)) {
                consume(Type.STAR, "Only .* is valid after a directive target");
                value += ".*";
            }
            return value;
        }

        private void assignmentOrExpression(Token start) {
            int marker = current;
            if (match(Type.IDENTIFIER)) {
                Token variable = previous();
                if (word("link")) {
                    requireBindableIdentifier(variable, "Link target");
                    Token source = consume(Type.IDENTIFIER, "Expected a source name after link");
                    requireBindableIdentifier(source, "Link source");
                    instructions.add(new FclInstruction.Link(start.line(), variable.text(), source.text()));
                    finishSimple();
                    return;
                }
                List<FclExpression> indices = new ArrayList<>();
                while (match(Type.LEFT_BRACKET)) {
                    indices.add(expression());
                    consume(Type.RIGHT_BRACKET, "Expected ']' after assignment index");
                }
                if (match(Type.PLUS_PLUS, Type.MINUS_MINUS)) {
                    validateUpdateTarget(variable);
                    instructions.add(new FclInstruction.Update(start.line(), variable.text(), indices,
                            previous().type() == Type.PLUS_PLUS ? 1 : -1));
                    finishSimple();
                    return;
                }
                if (match(Type.EQUAL)) {
                    if (variable.text().contains(".")) {
                        String[] members = variable.text().split("\\.");
                        if (RESERVED_MEMBER_ROOTS.contains(members[0])) {
                            fail(variable, "Assignment target cannot be a runtime namespace");
                        }
                        for (String member : members) {
                            if (!SIMPLE_IDENTIFIER.matcher(member).matches()) {
                                fail(variable, "Invalid member assignment target");
                            }
                        }
                    } else {
                        requireBindableIdentifier(variable, "Assignment target");
                    }
                    FclExpression value = expression();
                    instructions.add(new FclInstruction.Assignment(start.line(), variable.text(),
                            indices, value));
                    finishSimple();
                    return;
                }
            }
            current = marker;
            FclExpression expression = expression();
            instructions.add(new FclInstruction.Evaluation(start.line(), expression));
            finishSimple();
        }

        private void validateUpdateTarget(Token variable) {
            if (variable.text().contains(".")) {
                String[] members = variable.text().split("\\.");
                if (RESERVED_MEMBER_ROOTS.contains(members[0])) {
                    fail(variable, "Update target cannot be a runtime namespace");
                }
            } else {
                requireBindableIdentifier(variable, "Update target");
            }
        }

        private FclExpression expression() {
            return or();
        }

        private FclExpression or() {
            FclExpression expression = and();
            int operators = 0;
            while (match(Type.OR) || word("or")) {
                requireOperatorDepth(++operators);
                expression = new FclExpression.Binary(nextId(), "or", expression, and());
            }
            return expression;
        }

        private FclExpression and() {
            FclExpression expression = equality();
            int operators = 0;
            while (match(Type.AND) || word("and")) {
                requireOperatorDepth(++operators);
                expression = new FclExpression.Binary(nextId(), "and", expression, equality());
            }
            return expression;
        }

        private FclExpression equality() {
            FclExpression expression = comparison();
            int operators = 0;
            while (match(Type.EQUAL_EQUAL, Type.BANG_EQUAL)) {
                requireOperatorDepth(++operators);
                String operator = previous().text();
                expression = new FclExpression.Binary(nextId(), operator, expression,
                        comparison());
            }
            return expression;
        }

        private FclExpression comparison() {
            FclExpression expression = term();
            int operators = 0;
            while (match(Type.LESS, Type.LESS_EQUAL, Type.GREATER, Type.GREATER_EQUAL)) {
                requireOperatorDepth(++operators);
                String operator = previous().text();
                expression = new FclExpression.Binary(nextId(), operator, expression, term());
            }
            return expression;
        }

        private FclExpression term() {
            FclExpression expression = factor();
            int operators = 0;
            while (match(Type.PLUS, Type.MINUS)) {
                requireOperatorDepth(++operators);
                String operator = previous().text();
                expression = new FclExpression.Binary(nextId(), operator, expression, factor());
            }
            return expression;
        }

        private FclExpression factor() {
            FclExpression expression = unary();
            int operators = 0;
            while (match(Type.STAR, Type.SLASH, Type.PERCENT)) {
                requireOperatorDepth(++operators);
                String operator = previous().text();
                expression = new FclExpression.Binary(nextId(), operator, expression, unary());
            }
            return expression;
        }

        private FclExpression unary() {
            List<String> operators = new ArrayList<>();
            while (true) {
                if (match(Type.BANG, Type.MINUS, Type.HASH)) {
                    operators.add(previous().text());
                } else if (word("not")) {
                    operators.add("!");
                } else {
                    break;
                }
                requireOperatorDepth(operators.size());
            }
            FclExpression expression = postfix();
            for (int index = operators.size() - 1; index >= 0; index--) {
                if (expression instanceof FclExpression.Literal literal
                        && literal.value() instanceof java.math.BigInteger) {
                    if (!operators.get(index).equals("-")) fail(peek(), "Number literal out of range");
                    expression = new FclExpression.Literal(nextId(), Long.MIN_VALUE);
                } else {
                    expression = new FclExpression.Unary(nextId(), operators.get(index), expression);
                }
            }
            if (expression instanceof FclExpression.Literal literal
                    && literal.value() instanceof java.math.BigInteger) fail(peek(), "Number literal out of range");
            return expression;
        }

        private FclExpression postfix() {
            FclExpression expression = primary();
            while (true) {
                // Hash-qualified package calls: "<64-hex-sha256>".function(...). The
                // qualifier is the immutable package identity; the dot form keeps the
                // hash out of the identifier grammar.
                if (expression instanceof FclExpression.Literal literal
                        && literal.value() instanceof String text
                        && text.matches("(?i)[0-9a-f]{64}")
                        && match(Type.DOT)) {
                    Token member = consume(Type.IDENTIFIER,
                            "Expected a function name after '\".\"'");
                    expression = new FclExpression.Variable(nextId(),
                            text.toLowerCase(java.util.Locale.ROOT) + "." + member.text());
                    continue;
                }
                if (match(Type.LEFT_PAREN)) {
                    FclExpression.Variable variable = expression instanceof FclExpression.Variable named
                            ? named : null;
                    if (variable != null && DESTROY_FUNCTIONS.contains(variable.name())) {
                        if (check(Type.IDENTIFIER) && !RESERVED_WORDS.contains(peek().text())) {
                            expression = destroyTarget(variable.name());
                            continue;
                        }
                        if (!check(Type.IDENTIFIER) || !peek().text().equals("null")) {
                            fail(peek(), variable.name() + " expects a symbol target or null");
                        }
                    }
                    List<FclExpression> arguments = new ArrayList<>();
                    if (!check(Type.RIGHT_PAREN)) {
                        do {
                            arguments.add(expression());
                        } while (match(Type.COMMA));
                    }
                    consume(Type.RIGHT_PAREN, "Expected ')' after arguments");
                    if (variable != null) {
                        expression = new FclExpression.Call(nextId(), variable.name(), arguments);
                    } else if (expression instanceof FclExpression.Member member) {
                        expression = new FclExpression.MethodCall(nextId(), member.target(),
                                member.name(), arguments);
                    } else {
                        fail(previous(), "Only named functions and object methods can be called");
                    }
                    continue;
                }
                if (match(Type.LEFT_BRACKET)) {
                    FclExpression index = expression();
                    consume(Type.RIGHT_BRACKET, "Expected ']' after index");
                    expression = new FclExpression.Index(nextId(), expression, index);
                    continue;
                }
                if (match(Type.PLUS_PLUS, Type.MINUS_MINUS)) {
                    return updateExpression(expression, previous());
                }
                if (match(Type.DOT)) {
                    Token member = consume(Type.IDENTIFIER, "Expected member name after '.'");
                    if (!SIMPLE_IDENTIFIER.matcher(member.text()).matches()) {
                        fail(member, "Invalid member name");
                    }
                    expression = new FclExpression.Member(nextId(), expression, member.text());
                    continue;
                }
                return expression;
            }
        }

        private FclExpression updateExpression(FclExpression target, Token operator) {
            UpdateTarget update = updateTarget(target);
            return new FclExpression.Update(nextId(), update.variable(), update.indices(),
                    operator.type() == Type.PLUS_PLUS ? 1 : -1);
        }

        private UpdateTarget updateTarget(FclExpression expression) {
            List<FclExpression> indices = new ArrayList<>();
            FclExpression current = expression;
            while (current instanceof FclExpression.Index index) {
                indices.addFirst(index.index());
                current = index.target();
            }
            if (!(current instanceof FclExpression.Variable)) {
                fail(previous(), "++ and -- require a variable, field, or indexed value");
            }
            FclExpression.Variable variable = (FclExpression.Variable) current;
            Token synthetic = new Token(Type.IDENTIFIER, variable.name(), null, previous().line(), previous().column());
            validateUpdateTarget(synthetic);
            return new UpdateTarget(variable.name(), indices);
        }

        /**
         * Parses a {@code memory.destroy} delete target: a symbol name optionally followed
         * by index brackets. Anything else (literals, strings, binary expressions, array or
         * map literals, function calls) is rejected here so the runtime always receives the
         * real root name plus the index path instead of a deep-copied value.
         */
        private FclExpression destroyTarget(String qualifiedName) {
            if (check(Type.RIGHT_PAREN)) {
                fail(peek(), qualifiedName + " expects a symbol target");
            }
            Token root = consume(Type.IDENTIFIER, qualifiedName
                    + " target must be a symbol name such as " + qualifiedName + "(a)");
            if (RESERVED_WORDS.contains(root.text())) {
                fail(root, root.text() + " is a reserved word");
            }
            List<FclExpression> indices = new ArrayList<>();
            while (match(Type.LEFT_BRACKET)) {
                indices.add(expression());
                consume(Type.RIGHT_BRACKET, "Expected ']' after destroy index");
            }
            if (check(Type.COMMA)) {
                fail(peek(), qualifiedName + " accepts exactly one target");
            }
            consume(Type.RIGHT_PAREN, "Expected ')' after destroy target");
            return new FclExpression.DestroyTarget(nextId(), qualifiedName, root.text(), indices);
        }

        private FclExpression primary() {
            if (match(Type.NUMBER, Type.STRING)) {
                return literal(previous().literal());
            }
            if (word("true")) return literal(true);
            if (word("false")) return literal(false);
            if (word("null")) return literal(null);
            if (word("new")) {
                Token className = consume(Type.IDENTIFIER, "Expected class name after new");
                requireBindableIdentifier(className, "Class name");
                consume(Type.LEFT_PAREN, "Expected '(' after class name");
                List<FclExpression> arguments = new ArrayList<>();
                if (!check(Type.RIGHT_PAREN)) {
                    do {
                        arguments.add(expression());
                    } while (match(Type.COMMA));
                }
                consume(Type.RIGHT_PAREN, "Expected ')' after constructor arguments");
                return new FclExpression.NewObject(nextId(), className.text(), arguments);
            }
            if (word("super")) {
                consume(Type.LEFT_PAREN, "Expected '(' after super");
                List<FclExpression> arguments = new ArrayList<>();
                if (!check(Type.RIGHT_PAREN)) {
                    do {
                        arguments.add(expression());
                    } while (match(Type.COMMA));
                }
                consume(Type.RIGHT_PAREN, "Expected ')' after super arguments");
                return new FclExpression.SuperConstructor(nextId(), arguments);
            }
            if (match(Type.IDENTIFIER)) {
                Token identifier = previous();
                if (RESERVED_WORDS.contains(identifier.text())) {
                    fail(identifier, identifier.text() + " is a reserved word");
                }
                return new FclExpression.Variable(nextId(), identifier.text());
            }
            if (match(Type.LEFT_PAREN)) {
                FclExpression expression = expression();
                consume(Type.RIGHT_PAREN, "Expected ')' after expression");
                return expression;
            }
            if (match(Type.LEFT_BRACKET)) {
                List<FclExpression> elements = new ArrayList<>();
                skipExpressionNewlines();
                if (!check(Type.RIGHT_BRACKET)) {
                    do {
                        skipExpressionNewlines();
                        elements.add(expression());
                        skipExpressionNewlines();
                    } while (match(Type.COMMA));
                }
                consume(Type.RIGHT_BRACKET, "Expected ']' after array literal");
                return new FclExpression.ArrayLiteral(nextId(), elements);
            }
            if (match(Type.LEFT_BRACE)) {
                List<FclExpression.MapEntry> entries = new ArrayList<>();
                skipExpressionNewlines();
                if (!check(Type.RIGHT_BRACE)) {
                    do {
                        skipExpressionNewlines();
                        FclExpression key;
                        if (check(Type.IDENTIFIER) && checkNext(Type.COLON)) {
                            key = literal(advance().text());
                        } else {
                            key = expression();
                        }
                        consume(Type.COLON, "Expected ':' after map key");
                        skipExpressionNewlines();
                        FclExpression value = expression();
                        entries.add(new FclExpression.MapEntry(key, value));
                        skipExpressionNewlines();
                    } while (match(Type.COMMA));
                }
                consume(Type.RIGHT_BRACE, "Expected '}' after map literal");
                return new FclExpression.MapLiteral(nextId(), entries);
            }
            fail(peek(), "Expected expression");
            throw new AssertionError("unreachable");
        }

        private FclExpression literal(Object value) {
            return new FclExpression.Literal(nextId(), value);
        }

        private long nextId() {
            return expressionId++;
        }

        private void requireOperatorDepth(int depth) {
            if (depth > MAX_OPERATOR_CHAIN) {
                fail(previous(), "Expression operator chain exceeds "
                        + MAX_OPERATOR_CHAIN + " operations");
            }
        }

        private void requireBindableIdentifier(Token token, String description) {
            if (RESERVED_WORDS.contains(token.text())) {
                fail(token, token.text() + " is a reserved word");
            }
            if (!simpleBindableIdentifier(token.text())) {
                fail(token, description + " must be a simple non-reserved identifier");
            }
        }

        private static boolean simpleBindableIdentifier(String value) {
            return SIMPLE_IDENTIFIER.matcher(value).matches()
                    && !RESERVED_WORDS.contains(value);
        }

        private void finishSimple() {
            if (match(Type.SEMICOLON, Type.NEWLINE)) return;
            if (check(Type.RIGHT_BRACE) || check(Type.EOF)) return;
            fail(peek(), "Expected end of statement");
        }

        private boolean atStatementEnd() {
            return check(Type.SEMICOLON) || check(Type.NEWLINE)
                    || check(Type.RIGHT_BRACE) || check(Type.EOF);
        }

        private void skipSeparators() {
            while (match(Type.SEMICOLON, Type.NEWLINE)) { }
        }

        private void skipExpressionNewlines() {
            while (match(Type.NEWLINE)) { }
        }

        private boolean word(String value) {
            if (check(Type.IDENTIFIER) && peek().text().equals(value)) {
                current++;
                return true;
            }
            return false;
        }

        private boolean match(Type... types) {
            for (Type type : types) {
                if (check(type)) {
                    current++;
                    return true;
                }
            }
            return false;
        }

        private Token consume(Type type, String message) {
            if (check(type)) return advance();
            fail(peek(), message);
            throw new AssertionError("unreachable");
        }

        private boolean check(Type type) {
            return peek().type() == type;
        }

        private boolean checkNext(Type type) {
            return current + 1 < tokens.size() && tokens.get(current + 1).type() == type;
        }

        private Token advance() {
            if (!check(Type.EOF)) current++;
            return previous();
        }

        private Token peek() {
            return tokens.get(current);
        }

        private Token previous() {
            return tokens.get(current - 1);
        }

        private void fail(Token token, String message) {
            throw new FclCompileException(message, token.line(), token.column());
        }

        private record UpdateTarget(String variable, List<FclExpression> indices) {
            private UpdateTarget { indices = List.copyOf(indices); }
        }
    }
}
