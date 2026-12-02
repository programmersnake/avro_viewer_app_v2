package com.dkostin.avro_viewer.app.config;

import com.dkostin.avro_viewer.app.domain.model.filter.FilterCriterion;
import com.dkostin.avro_viewer.app.domain.model.filter.FilterGroup;
import com.dkostin.avro_viewer.app.util.AvroPathResolver;
import com.dkostin.avro_viewer.app.util.DeepSearchEngine;
import com.dkostin.avro_viewer.app.util.PreparedMatcher;
import org.apache.avro.Schema;
import org.apache.avro.generic.GenericRecord;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

public final class FilterPredicateFactory {

    /**
     * Compiles filter criteria into a predicate on {@link GenericRecord}.
     * Uses {@link DeepSearchEngine} and {@link AvroPathResolver} directly on native
     * Avro object graphs without normalization overhead.
     */
    public Predicate<GenericRecord> compile(List<FilterGroup> groups) {
        if (groups == null || groups.isEmpty()) {
            return _ -> true;
        }

        List<Predicate<GenericRecord>> groupPredicates = new ArrayList<>();
        for (FilterGroup group : groups) {
            if (group == null || group.isEmpty()) continue;

            List<Predicate<GenericRecord>> preds = new ArrayList<>();
            for (FilterCriterion c : group.criteria()) {
                preds.add(toPredicate(c));
            }

            groupPredicates.add(rec -> {
                for (var p : preds) {
                    if (!p.test(rec)) return false;
                }
                return true;
            });
        }

        if (groupPredicates.isEmpty()) return _ -> true;
        if (groupPredicates.size() == 1) return groupPredicates.getFirst();

        // OR between groups
        return rec -> {
            for (var gp : groupPredicates) {
                if (gp.test(rec)) return true;
            }
            return false;
        };
    }

    private Predicate<GenericRecord> toPredicate(FilterCriterion c) {
        var op = c.op();
        Object raw = c.value();
        PreparedMatcher matcher = new PreparedMatcher(op, raw);

        if (c.isWildcard()) {
            return rec -> DeepSearchEngine.matches(rec, rec.getSchema(), matcher);
        }

        String fieldName = c.fieldName();
        if (fieldName == null) {
            return _ -> false;
        }

        if (fieldName.contains(".")) {
            String[] path = fieldName.split("\\.");
            return rec -> {
                AvroPathResolver.ResolvedNode resolved = AvroPathResolver.resolveSegments(rec, rec.getSchema(), path, 0);
                return DeepSearchEngine.matches(resolved.value(), resolved.schema(), matcher);
            };
        }

        return rec -> {
            Schema.Field f = rec.getSchema().getField(fieldName);
            if (f == null) {
                return DeepSearchEngine.matches(null, null, matcher);
            }
            return DeepSearchEngine.matches(rec.get(f.pos()), f.schema(), matcher);
        };
    }
}
