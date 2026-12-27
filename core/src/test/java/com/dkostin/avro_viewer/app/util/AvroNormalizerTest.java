package com.dkostin.avro_viewer.app.util;

import org.apache.avro.LogicalTypes;
import org.apache.avro.Schema;
import org.apache.avro.SchemaBuilder;
import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.GenericRecord;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

class AvroNormalizerTest {

    @Test
    @SuppressWarnings("unchecked")
    void normalizeGenericRecordWithDecimalBytes() {
        // Decimal Schema (Logical Type)
        Schema decimalSchema = Schema.create(Schema.Type.BYTES);
        LogicalTypes.decimal(10, 4).addToSchema(decimalSchema);

        // Record Schema containing the Decimal
        Schema schema = SchemaBuilder.record("TestRecord")
                .fields()
                .name("readingPrimary").type(decimalSchema).noDefault()
                .name("readingSecondary").type(decimalSchema).noDefault()
                .endRecord();

        // Base64 equivalent for testing
        // For value 1234.5678, we need its bytes
        // scale=4 means value = 1234.5678 * 10^4 = 12345678
        // 12345678 in hex is BC614E, which is 3 bytes: [-68, 97, 78]
        byte[] primaryBytes = new java.math.BigInteger("12345678").toByteArray();
        byte[] secondaryBytes = new java.math.BigInteger("500000").toByteArray(); // 50.0000

        GenericRecord record = new GenericData.Record(schema);
        record.put("readingPrimary", primaryBytes);
        record.put("readingSecondary", java.nio.ByteBuffer.wrap(secondaryBytes));

        // Attempt Normalization
        Object normalized = AvroNormalizer.normalize(record, schema);

        // Assertions
        assertInstanceOf(Map.class, normalized, "Normalized GenericRecord should be a Map");
        Map<String, Object> map = (Map<String, Object>) normalized;

        assertEquals(new BigDecimal("1234.5678"), map.get("readingPrimary"));
        assertEquals(new BigDecimal("50.0000"), map.get("readingSecondary"));
    }

    @Test
    void testNormalizeCollectionsAndPrimitives() {
        assertEquals("test", AvroNormalizer.normalize("test", null));
        assertEquals(123, AvroNormalizer.normalize(123, null));

        Map<String, Object> inputMap = Map.of("key", "value");
        Object mapOut = AvroNormalizer.normalize(inputMap, null);
        assertInstanceOf(Map.class, mapOut);
        assertEquals("value", ((Map<?, ?>) mapOut).get("key"));

        java.util.List<String> list = java.util.Arrays.asList("A", "B");
        Object listOut = AvroNormalizer.normalize(list, null);
        assertInstanceOf(java.util.Collection.class, listOut);
        assertEquals(2, ((java.util.Collection<?>) listOut).size());
    }

    @Test
    void testNormalizeMultiBranchUnionRecord() {
        Schema recA = SchemaBuilder.record("RecA").fields().requiredString("aField").endRecord();
        Schema recB = SchemaBuilder.record("RecB").fields().requiredString("bField").endRecord();
        Schema unionSchema = Schema.createUnion(Schema.create(Schema.Type.NULL), recA, recB);

        Schema rootSchema = SchemaBuilder.record("Root").fields()
                .name("poly").type(unionSchema).noDefault()
                .endRecord();

        GenericRecord b = new GenericData.Record(recB);
        b.put("bField", "helloB");

        GenericRecord root = new GenericData.Record(rootSchema);
        root.put("poly", b);

        Object normalized = AvroNormalizer.normalize(root, rootSchema);
        assertInstanceOf(Map.class, normalized);
        @SuppressWarnings("unchecked")
        Map<String, Object> map = (Map<String, Object>) normalized;
        @SuppressWarnings("unchecked")
        Map<String, Object> poly = (Map<String, Object>) map.get("poly");
        assertEquals("helloB", poly.get("bField"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void testNormalizeLargeBinaryPayloadIsLossless() {
        byte[] payload = new byte[2048];
        for (int i = 0; i < payload.length; i++) {
            payload[i] = (byte) (i & 0xFF);
        }
        Schema schema = SchemaBuilder.record("BlobRecord").fields()
                .requiredBytes("payload")
                .endRecord();
        GenericRecord rec = new GenericData.Record(schema);
        rec.put("payload", java.nio.ByteBuffer.wrap(payload));

        Map<String, Object> normalized = (Map<String, Object>) AvroNormalizer.normalize(rec, schema);
        Map<String, Object> wrapped = (Map<String, Object>) normalized.get("payload");
        String b64 = (String) wrapped.get("__bytes_b64__");
        byte[] decoded = java.util.Base64.getDecoder().decode(b64);
        org.junit.jupiter.api.Assertions.assertArrayEquals(payload, decoded);
    }
}
