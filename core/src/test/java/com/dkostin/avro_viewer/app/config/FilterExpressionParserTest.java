package com.dkostin.avro_viewer.app.config;

import com.dkostin.avro_viewer.app.domain.model.filter.FilterCriterion;
import com.dkostin.avro_viewer.app.domain.model.filter.FilterGroup;
import com.dkostin.avro_viewer.app.domain.model.filter.MatchOperation;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FilterExpressionParserTest {

    @Test
    void parsesBlankToEmptyList() {
        assertTrue(FilterExpressionParser.parse(null).isEmpty());
        assertTrue(FilterExpressionParser.parse("   ").isEmpty());
    }

    @Test
    void parsesAllSupportedOperatorsAndWildcard() {
        String expr = "region = north AND metric > 10.5 AND score < 99.9 "
                + "AND code != \"BAD-1\" AND label contains \"alpha\" "
                + "AND name starts_with \"dev-\" AND suffix ends_with \"-v2\" "
                + "AND tags in (a, b, \"c,d\") AND note is not null "
                + "AND backup is null AND items size > 1 AND * ~ ok";

        List<FilterGroup> groups = FilterExpressionParser.parse(expr);
        assertEquals(1, groups.size());
        List<FilterCriterion> criteria = groups.getFirst().criteria();
        assertEquals(12, criteria.size());

        assertEquals(MatchOperation.EQUALS, criteria.get(0).op());
        assertEquals(MatchOperation.GREATER_THAN, criteria.get(1).op());
        assertEquals(MatchOperation.LESS_THAN, criteria.get(2).op());
        assertEquals(MatchOperation.NOT_EQUALS, criteria.get(3).op());
        assertEquals(MatchOperation.CONTAINS, criteria.get(4).op());
        assertEquals(MatchOperation.STARTS_WITH, criteria.get(5).op());
        assertEquals(MatchOperation.ENDS_WITH, criteria.get(6).op());
        assertEquals(MatchOperation.IN, criteria.get(7).op());
        assertEquals("a, b, c\\,d", criteria.get(7).value());
        assertEquals(MatchOperation.NOT_NULL, criteria.get(8).op());
        assertEquals(MatchOperation.IS_NULL, criteria.get(9).op());
        assertEquals(MatchOperation.SIZE_GREATER_THAN, criteria.get(10).op());
        assertTrue(criteria.get(11).isWildcard());
        assertEquals(MatchOperation.CONTAINS, criteria.get(11).op());
    }

    @Test
    void convertsParenthesizedBooleanExpressionsToDnf() {
        List<FilterGroup> groups = FilterExpressionParser.parse(
                "(region = north || region = south) && (tier = core OR tier = edge)"
        );
        assertEquals(4, groups.size());
        for (FilterGroup g : groups) {
            assertEquals(2, g.criteria().size());
        }

        String formatted = FilterExpressionFormatter.format(groups);
        assertTrue(formatted.contains("OR"));
        assertTrue(formatted.contains("AND"));
    }

    @Test
    void parsesCompactCriteria() {
        FilterCriterion c1 = FilterExpressionParser.parseCompactCriterion("device.status:eq:ACTIVE");
        assertEquals("device.status", c1.fieldName());
        assertEquals(MatchOperation.EQUALS, c1.op());
        assertEquals("ACTIVE", c1.value());

        FilterCriterion c2 = FilterExpressionParser.parseCompactCriterion("payload:is_null");
        assertEquals("payload", c2.fieldName());
        assertEquals(MatchOperation.IS_NULL, c2.op());
        assertNull(c2.value());
    }

    @Test
    void rejectsMalformedSyntaxAndExcessiveDnfExpansion() {
        assertThrows(IllegalArgumentException.class, () -> FilterExpressionParser.parse("(region = north"));
        assertThrows(IllegalArgumentException.class, () -> FilterExpressionParser.parse("region = \"unterminated"));
        assertThrows(IllegalArgumentException.class, () -> FilterExpressionParser.parse("region unknownOp val"));

        // 2^7 = 128 OR groups > MAX_DNF_GROUPS (64)
        String explosive = "(a=1 OR a=2) AND (b=1 OR b=2) AND (c=1 OR c=2) AND (d=1 OR d=2) "
                + "AND (e=1 OR e=2) AND (f=1 OR f=2) AND (g=1 OR g=2)";
        assertThrows(IllegalArgumentException.class, () -> FilterExpressionParser.parse(explosive));
    }
}
