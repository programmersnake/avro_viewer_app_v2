package com.dkostin.avro_viewer.app.config;

import com.dkostin.avro_viewer.app.domain.model.filter.FilterCriterion;
import com.dkostin.avro_viewer.app.domain.model.filter.FilterGroup;
import com.dkostin.avro_viewer.app.domain.model.filter.FilterOption;
import com.dkostin.avro_viewer.app.domain.model.filter.MatchOperation;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Parses boolean filter expressions into Disjunctive Normal Form ({@code List<FilterGroup>}).
 * <p>
 * Grammar:
 * <pre>
 *   expr       := or_expr
 *   or_expr    := and_expr ( ('OR' | '||') and_expr )*
 *   and_expr   := primary ( ('AND' | '&&') primary )*
 *   primary    := '(' expr ')' | criterion
 *   criterion  := field ( 'is' 'not'? 'null'
 *                       | 'not' 'null'
 *                       | 'size' ('=' | '==' | '>' | '<') value
 *                       | 'in' '(' value (',' value)* ')'
 *                       | op value )
 * </pre>
 */
public final class FilterExpressionParser {

    public static final int MAX_DNF_GROUPS = 64;

    private FilterExpressionParser() {}

    public static List<FilterGroup> parse(String input) {
        if (input == null || input.isBlank()) {
            return List.of();
        }
        List<Token> tokens = tokenize(input);
        Parser parser = new Parser(tokens);
        AstNode ast = parser.parseExpression();
        if (parser.hasMore()) {
            Token t = parser.peek();
            throw new IllegalArgumentException("Unexpected token '" + t.text() + "' at position " + t.pos());
        }
        List<List<FilterCriterion>> clauses = toDnf(ast);
        List<FilterGroup> groups = new ArrayList<>(clauses.size());
        for (List<FilterCriterion> clause : clauses) {
            if (!clause.isEmpty()) {
                groups.add(new FilterGroup(clause));
            }
        }
        return List.copyOf(groups);
    }

    /**
     * Parses a compact {@code field:op:value} or {@code field:is_null} specification.
     */
    public static FilterCriterion parseCompactCriterion(String spec) {
        if (spec == null || spec.isBlank()) {
            throw new IllegalArgumentException("Filter specification cannot be blank");
        }
        int firstColon = spec.indexOf(':');
        if (firstColon <= 0) {
            throw new IllegalArgumentException("Expected field:op[:value] format, got: " + spec);
        }
        String fieldRaw = spec.substring(0, firstColon).trim();
        String rest = spec.substring(firstColon + 1);
        int secondColon = rest.indexOf(':');

        String opRaw;
        String valueRaw;
        if (secondColon < 0) {
            opRaw = rest.trim();
            valueRaw = null;
        } else {
            opRaw = rest.substring(0, secondColon).trim();
            valueRaw = rest.substring(secondColon + 1);
        }

        FilterOption option = "*".equals(fieldRaw) ? FilterOption.ALL_FIELDS : FilterOption.ofField(fieldRaw);
        MatchOperation op = parseOperatorName(opRaw);

        if (op == MatchOperation.IS_NULL || op == MatchOperation.NOT_NULL) {
            return new FilterCriterion(option, op, null);
        }
        if (valueRaw == null) {
            throw new IllegalArgumentException("Operator '" + opRaw + "' requires a value in: " + spec);
        }
        return new FilterCriterion(option, op, valueRaw);
    }

    private static MatchOperation parseOperatorName(String opRaw) {
        String norm = opRaw.toLowerCase(Locale.ROOT).trim();
        return switch (norm) {
            case "=", "==", "eq", "equals" -> MatchOperation.EQUALS;
            case "!=", "<>", "ne", "neq", "not_equals", "not equals" -> MatchOperation.NOT_EQUALS;
            case "~", "contains" -> MatchOperation.CONTAINS;
            case "^=", "starts_with", "startswith", "starts with" -> MatchOperation.STARTS_WITH;
            case "$=", "ends_with", "endswith", "ends with" -> MatchOperation.ENDS_WITH;
            case ">", "gt" -> MatchOperation.GREATER_THAN;
            case "<", "lt" -> MatchOperation.LESS_THAN;
            case "in" -> MatchOperation.IN;
            case "is_null", "isnull", "is null" -> MatchOperation.IS_NULL;
            case "not_null", "notnull", "is_not_null", "not null", "is not null" -> MatchOperation.NOT_NULL;
            case "size_eq", "size=", "size==" -> MatchOperation.SIZE_EQUALS;
            case "size_gt", "size>" -> MatchOperation.SIZE_GREATER_THAN;
            case "size_lt", "size<" -> MatchOperation.SIZE_LESS_THAN;
            default -> throw new IllegalArgumentException("Unknown filter operator: " + opRaw);
        };
    }

    // ---------------- AST & DNF conversion ----------------

    private sealed interface AstNode permits OrNode, AndNode, LeafNode {}

    private record OrNode(AstNode left, AstNode right) implements AstNode {}

    private record AndNode(AstNode left, AstNode right) implements AstNode {}

    private record LeafNode(FilterCriterion criterion) implements AstNode {}

    private static List<List<FilterCriterion>> toDnf(AstNode node) {
        return switch (node) {
            case LeafNode(var c) -> List.of(List.of(c));
            case OrNode(var l, var r) -> {
                List<List<FilterCriterion>> left = toDnf(l);
                List<List<FilterCriterion>> right = toDnf(r);
                if (left.size() + right.size() > MAX_DNF_GROUPS) {
                    throw new IllegalArgumentException(
                            "Filter expression expands to more than " + MAX_DNF_GROUPS + " OR groups; please simplify");
                }
                List<List<FilterCriterion>> combined = new ArrayList<>(left.size() + right.size());
                combined.addAll(left);
                combined.addAll(right);
                yield combined;
            }
            case AndNode(var l, var r) -> {
                List<List<FilterCriterion>> left = toDnf(l);
                List<List<FilterCriterion>> right = toDnf(r);
                long product = (long) left.size() * right.size();
                if (product > MAX_DNF_GROUPS) {
                    throw new IllegalArgumentException(
                            "Filter expression expands to " + product + " OR groups (max " + MAX_DNF_GROUPS + "); please simplify");
                }
                List<List<FilterCriterion>> combined = new ArrayList<>((int) product);
                for (List<FilterCriterion> lc : left) {
                    for (List<FilterCriterion> rc : right) {
                        List<FilterCriterion> merged = new ArrayList<>(lc.size() + rc.size());
                        merged.addAll(lc);
                        merged.addAll(rc);
                        combined.add(merged);
                    }
                }
                yield combined;
            }
        };
    }

    // ---------------- Lexer ----------------

    private enum TokenType {
        IDENT, STRING, LPAREN, RPAREN, COMMA, OP, EOF
    }

    private record Token(TokenType type, String text, int pos) {}

    private static List<Token> tokenize(String input) {
        List<Token> tokens = new ArrayList<>();
        int len = input.length();
        int i = 0;

        while (i < len) {
            char c = input.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }

            if (c == '(') {
                tokens.add(new Token(TokenType.LPAREN, "(", i++));
                continue;
            }
            if (c == ')') {
                tokens.add(new Token(TokenType.RPAREN, ")", i++));
                continue;
            }
            if (c == ',') {
                tokens.add(new Token(TokenType.COMMA, ",", i++));
                continue;
            }

            // Two-char symbolic operators
            if (i + 1 < len) {
                String two = input.substring(i, i + 2);
                if (two.equals("&&") || two.equals("||") || two.equals("==") || two.equals("!=")
                        || two.equals("<>") || two.equals("^=") || two.equals("$=")) {
                    tokens.add(new Token(TokenType.OP, two, i));
                    i += 2;
                    continue;
                }
            }

            // Single-char symbolic operators
            if (c == '=' || c == '~' || c == '>' || c == '<') {
                tokens.add(new Token(TokenType.OP, String.valueOf(c), i++));
                continue;
            }

            // Quoted string literal
            if (c == '"' || c == '\'') {
                int start = i;
                char quote = c;
                i++;
                StringBuilder sb = new StringBuilder();
                boolean closed = false;
                while (i < len) {
                    char ch = input.charAt(i);
                    if (ch == '\\' && i + 1 < len) {
                        char next = input.charAt(i + 1);
                        if (next == 'n') sb.append('\n');
                        else if (next == 't') sb.append('\t');
                        else if (next == 'r') sb.append('\r');
                        else sb.append(next);
                        i += 2;
                    } else if (ch == quote) {
                        i++;
                        closed = true;
                        break;
                    } else {
                        sb.append(ch);
                        i++;
                    }
                }
                if (!closed) {
                    throw new IllegalArgumentException("Unterminated string literal at position " + start);
                }
                tokens.add(new Token(TokenType.STRING, sb.toString(), start));
                continue;
            }

            // Unquoted identifier, path, number, or keyword
            int start = i;
            StringBuilder sb = new StringBuilder();
            while (i < len) {
                char ch = input.charAt(i);
                if (Character.isWhitespace(ch) || ch == '(' || ch == ')' || ch == ','
                        || ch == '=' || ch == '~' || ch == '>' || ch == '<'
                        || ch == '"' || ch == '\'') {
                    break;
                }
                if ((ch == '!' || ch == '^' || ch == '$' || ch == '&' || ch == '|') && i + 1 < len) {
                    char next = input.charAt(i + 1);
                    if ((ch == '!' && next == '=') || (ch == '^' && next == '=') || (ch == '$' && next == '=')
                            || (ch == '&' && next == '&') || (ch == '|' && next == '|')) {
                        break;
                    }
                }
                sb.append(ch);
                i++;
            }
            tokens.add(new Token(TokenType.IDENT, sb.toString(), start));
        }

        tokens.add(new Token(TokenType.EOF, "", len));
        return tokens;
    }

    // ---------------- Recursive-descent Parser ----------------

    private static final class Parser {
        private final List<Token> tokens;
        private int cursor = 0;

        Parser(List<Token> tokens) {
            this.tokens = tokens;
        }

        boolean hasMore() {
            return peek().type() != TokenType.EOF;
        }

        Token peek() {
            return tokens.get(cursor);
        }

        Token consume() {
            Token t = tokens.get(cursor);
            if (t.type() != TokenType.EOF) {
                cursor++;
            }
            return t;
        }

        boolean matchKeyword(String kw) {
            Token t = peek();
            if (t.type() == TokenType.IDENT && t.text().equalsIgnoreCase(kw)) {
                consume();
                return true;
            }
            return false;
        }

        boolean matchOp(String op) {
            Token t = peek();
            if (t.type() == TokenType.OP && t.text().equals(op)) {
                consume();
                return true;
            }
            return false;
        }

        AstNode parseExpression() {
            return parseOr();
        }

        AstNode parseOr() {
            AstNode left = parseAnd();
            while (matchKeyword("OR") || matchOp("||")) {
                AstNode right = parseAnd();
                left = new OrNode(left, right);
            }
            return left;
        }

        AstNode parseAnd() {
            AstNode left = parsePrimary();
            while (matchKeyword("AND") || matchOp("&&")) {
                AstNode right = parsePrimary();
                left = new AndNode(left, right);
            }
            return left;
        }

        AstNode parsePrimary() {
            if (peek().type() == TokenType.LPAREN) {
                consume();
                AstNode inner = parseExpression();
                if (peek().type() != TokenType.RPAREN) {
                    throw new IllegalArgumentException("Expected ')' at position " + peek().pos());
                }
                consume();
                return inner;
            }
            return new LeafNode(parseCriterion());
        }

        FilterCriterion parseCriterion() {
            Token fieldToken = consume();
            if (fieldToken.type() != TokenType.IDENT && fieldToken.type() != TokenType.STRING) {
                throw new IllegalArgumentException("Expected field name at position " + fieldToken.pos());
            }
            String fieldName = fieldToken.text().trim();
            if (fieldName.isEmpty()) {
                throw new IllegalArgumentException("Empty field name at position " + fieldToken.pos());
            }
            FilterOption option = "*".equals(fieldName) ? FilterOption.ALL_FIELDS : FilterOption.ofField(fieldName);

            // Handle IS NULL / IS NOT NULL
            if (matchKeyword("is")) {
                if (matchKeyword("not")) {
                    expectKeyword("null");
                    return new FilterCriterion(option, MatchOperation.NOT_NULL, null);
                }
                expectKeyword("null");
                return new FilterCriterion(option, MatchOperation.IS_NULL, null);
            }

            // Handle NOT NULL
            if (matchKeyword("not")) {
                expectKeyword("null");
                return new FilterCriterion(option, MatchOperation.NOT_NULL, null);
            }

            // Handle SIZE (= | == | > | <) N
            if (matchKeyword("size")) {
                Token sizeOpToken = consume();
                MatchOperation sizeOp;
                if (sizeOpToken.type() == TokenType.OP) {
                    sizeOp = switch (sizeOpToken.text()) {
                        case "=", "==" -> MatchOperation.SIZE_EQUALS;
                        case ">" -> MatchOperation.SIZE_GREATER_THAN;
                        case "<" -> MatchOperation.SIZE_LESS_THAN;
                        default -> throw new IllegalArgumentException(
                                "Invalid size operator '" + sizeOpToken.text() + "' at position " + sizeOpToken.pos());
                    };
                } else if (sizeOpToken.type() == TokenType.IDENT && sizeOpToken.text().equalsIgnoreCase("equals")) {
                    sizeOp = MatchOperation.SIZE_EQUALS;
                } else {
                    throw new IllegalArgumentException(
                            "Expected operator after 'size' at position " + sizeOpToken.pos());
                }
                String val = parseLiteralValue();
                return new FilterCriterion(option, sizeOp, val);
            }

            // Handle IN (v1, v2, ...)
            if (matchKeyword("in")) {
                if (peek().type() != TokenType.LPAREN) {
                    throw new IllegalArgumentException("Expected '(' after 'in' at position " + peek().pos());
                }
                consume();
                List<String> values = new ArrayList<>();
                if (peek().type() != TokenType.RPAREN) {
                    values.add(escapeComma(parseLiteralValue()));
                    while (peek().type() == TokenType.COMMA) {
                        consume();
                        values.add(escapeComma(parseLiteralValue()));
                    }
                }
                if (peek().type() != TokenType.RPAREN) {
                    throw new IllegalArgumentException("Expected ')' closing 'in' list at position " + peek().pos());
                }
                consume();
                if (values.isEmpty()) {
                    throw new IllegalArgumentException("'in (...)' requires at least one value");
                }
                return new FilterCriterion(option, MatchOperation.IN, String.join(", ", values));
            }

            // Standard binary operator
            Token opToken = consume();
            MatchOperation op = resolveBinaryOp(opToken);
            String value = parseLiteralValue();
            return new FilterCriterion(option, op, value);
        }

        private void expectKeyword(String kw) {
            if (!matchKeyword(kw)) {
                throw new IllegalArgumentException("Expected '" + kw + "' at position " + peek().pos());
            }
        }

        private String parseLiteralValue() {
            Token val = consume();
            if (val.type() != TokenType.STRING && val.type() != TokenType.IDENT) {
                throw new IllegalArgumentException("Expected literal value at position " + val.pos());
            }
            return val.text();
        }

        private MatchOperation resolveBinaryOp(Token opToken) {
            if (opToken.type() == TokenType.OP) {
                return switch (opToken.text()) {
                    case "=", "==" -> MatchOperation.EQUALS;
                    case "!=", "<>" -> MatchOperation.NOT_EQUALS;
                    case ">" -> MatchOperation.GREATER_THAN;
                    case "<" -> MatchOperation.LESS_THAN;
                    case "~" -> MatchOperation.CONTAINS;
                    case "^=" -> MatchOperation.STARTS_WITH;
                    case "$=" -> MatchOperation.ENDS_WITH;
                    default -> throw new IllegalArgumentException(
                            "Unsupported operator '" + opToken.text() + "' at position " + opToken.pos());
                };
            }
            if (opToken.type() == TokenType.IDENT) {
                return switch (opToken.text().toLowerCase(Locale.ROOT)) {
                    case "equals", "eq" -> MatchOperation.EQUALS;
                    case "not_equals", "ne", "neq" -> MatchOperation.NOT_EQUALS;
                    case "contains" -> MatchOperation.CONTAINS;
                    case "starts_with", "startswith" -> MatchOperation.STARTS_WITH;
                    case "ends_with", "endswith" -> MatchOperation.ENDS_WITH;
                    case "gt" -> MatchOperation.GREATER_THAN;
                    case "lt" -> MatchOperation.LESS_THAN;
                    default -> throw new IllegalArgumentException(
                            "Unknown operator '" + opToken.text() + "' at position " + opToken.pos());
                };
            }
            throw new IllegalArgumentException("Expected operator at position " + opToken.pos());
        }

        private static String escapeComma(String s) {
            return s.replace(",", "\\,");
        }
    }
}
