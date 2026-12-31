/*
 * Copyright 2012-2025 CodeLibs Project and the Others.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND,
 * either express or implied. See the License for the specific language
 * governing permissions and limitations under the License.
 */
package org.codelibs.opensearch.minhash.index.mapper;

import static org.codelibs.opensearch.runner.OpenSearchRunner.newConfigs;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.codelibs.opensearch.runner.OpenSearchRunner;
import org.opensearch.action.DocWriteResponse.Result;
import org.opensearch.action.get.GetResponse;
import org.opensearch.action.index.IndexResponse;
import org.opensearch.action.search.SearchResponse;
import org.opensearch.common.document.DocumentField;
import org.opensearch.common.settings.Settings;
import org.opensearch.common.settings.Settings.Builder;
import org.opensearch.common.xcontent.XContentFactory;
import org.opensearch.common.xcontent.XContentType;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.core.xcontent.XContentBuilder;
import org.opensearch.index.mapper.MapperParsingException;
import org.opensearch.index.query.QueryBuilder;
import org.opensearch.index.query.QueryBuilders;
import org.opensearch.index.reindex.ReindexAction;
import org.opensearch.index.reindex.ReindexRequestBuilder;
import org.opensearch.search.SearchHit;
import org.opensearch.search.aggregations.AggregationBuilders;
import org.opensearch.search.aggregations.bucket.nested.Nested;
import org.opensearch.search.aggregations.bucket.terms.Terms;
import org.opensearch.search.collapse.CollapseBuilder;
import org.opensearch.search.sort.SortOrder;

import com.google.common.collect.Lists;

import junit.framework.TestCase;

public class MinHashFieldMapperTest extends TestCase {

    private static final String TEXT = "OpenSearch is a distributed search and analytics engine based on Apache Lucene.";

    // TEXT split in the middle of words: the chunks only give TEXT back when joined without a separator
    private static final String[] TEXT_CHUNKS =
            { "OpenSearch is a distri", "buted search and analytics engine based on Apache Lu", "cene." };

    // signatures of TEXT, and of a value without tokens for _id "2", as computed before values were joined
    private static final String TEXT_BITS = "01111001000111100010000101000000100110101101001001000011001001000000001100"
            + "001100100001011101000100111110111101011110010100111101";

    private static final String TEXT_BASE64 = "eR4hQJrSQyQDDIXRPvXlPQ==";

    private static final String NO_TOKEN_BITS = "0000111010000010100010011111001010111111100100100111011001001001110111010"
            + "0100101000100011011101111000010101110110110011101011001";

    private static final String NO_TOKEN_BASE64 = "DoKJ8r+SdkndJRG7wrtnWQ==";

    private OpenSearchRunner runner;
    private String clusterName;

    @Override
    protected void setUp() throws Exception {
        clusterName = "es-minhash-mapper-test-" + System.currentTimeMillis();
        runner = new OpenSearchRunner();
        runner.onBuild(new OpenSearchRunner.Builder() {
            @Override
            public void build(final int number, final Builder settingsBuilder) {
                settingsBuilder.put("http.cors.enabled", true);
                settingsBuilder.put("http.cors.allow-origin", "*");
                settingsBuilder.put("discovery.type", "single-node");
            }
        }).build(newConfigs().clusterName(clusterName).numOfNode(1)
                .pluginTypes("org.codelibs.opensearch.minhash.MinHashPlugin"));
        runner.ensureYellow();
    }

    @Override
    protected void tearDown() throws Exception {
        runner.close();
        runner.clean();
    }

    public void test_basicMinHashField() throws Exception {
        final String index = "test_basic";

        // Create index with minhash analyzer
        final String indexSettings = "{\"index\":{\"analysis\":{" +
                "\"analyzer\":{\"minhash_analyzer\":{\"type\":\"custom\",\"tokenizer\":\"standard\",\"filter\":[\"minhash\"]}}}}}";

        runner.createIndex(index, Settings.builder()
                .loadFromSource(indexSettings, XContentType.JSON).build());
        runner.ensureYellow(index);

        // Create mapping with minhash field
        final XContentBuilder mappingBuilder = XContentFactory.jsonBuilder()
                .startObject()
                .startObject("properties")
                .startObject("content")
                .field("type", "text")
                .field("copy_to", "minhash_value")
                .endObject()
                .startObject("minhash_value")
                .field("type", "minhash")
                .field("minhash_analyzer", "minhash_analyzer")
                .endObject()
                .endObject()
                .endObject();

        runner.createMapping(index, mappingBuilder);

        // Index a document
        final IndexResponse indexResponse = runner.insert(index, "1",
                "{\"content\":\"This is a test document\"}");
        assertEquals(Result.CREATED, indexResponse.getResult());
        runner.refresh();

        // Retrieve and verify
        final GetResponse response = runner.client().prepareGet(index, "1")
                .setStoredFields("minhash_value")
                .execute()
                .actionGet();

        assertTrue(response.isExists());
        final DocumentField field = response.getField("minhash_value");
        assertNotNull(field);
        final String value = (String) field.getValue();
        assertNotNull(value);
        assertFalse(value.isEmpty());
    }

    public void test_storedField() throws Exception {
        final String index = "test_stored";

        final String indexSettings = "{\"index\":{\"analysis\":{" +
                "\"analyzer\":{\"minhash_analyzer\":{\"type\":\"custom\",\"tokenizer\":\"standard\",\"filter\":[\"minhash\"]}}}}}";

        runner.createIndex(index, Settings.builder()
                .loadFromSource(indexSettings, XContentType.JSON).build());
        runner.ensureYellow(index);

        // Create mapping with stored=true
        final XContentBuilder mappingBuilder = XContentFactory.jsonBuilder()
                .startObject()
                .startObject("properties")
                .startObject("content")
                .field("type", "text")
                .field("copy_to", "minhash_value")
                .endObject()
                .startObject("minhash_value")
                .field("type", "minhash")
                .field("store", true)
                .field("minhash_analyzer", "minhash_analyzer")
                .endObject()
                .endObject()
                .endObject();

        runner.createMapping(index, mappingBuilder);

        final IndexResponse indexResponse = runner.insert(index, "1",
                "{\"content\":\"Stored field test\"}");
        assertEquals(Result.CREATED, indexResponse.getResult());
        runner.refresh();

        final GetResponse response = runner.client().prepareGet(index, "1")
                .setStoredFields("minhash_value")
                .execute()
                .actionGet();

        assertTrue(response.isExists());
        final DocumentField field = response.getField("minhash_value");
        assertNotNull(field);
        assertNotNull(field.getValue());
    }

    public void test_notStoredField() throws Exception {
        final String index = "test_not_stored";

        final String indexSettings = "{\"index\":{\"analysis\":{" +
                "\"analyzer\":{\"minhash_analyzer\":{\"type\":\"custom\",\"tokenizer\":\"standard\",\"filter\":[\"minhash\"]}}}}}";

        runner.createIndex(index, Settings.builder()
                .loadFromSource(indexSettings, XContentType.JSON).build());
        runner.ensureYellow(index);

        // Create mapping with stored=false
        final XContentBuilder mappingBuilder = XContentFactory.jsonBuilder()
                .startObject()
                .startObject("properties")
                .startObject("content")
                .field("type", "text")
                .field("copy_to", "minhash_value")
                .endObject()
                .startObject("minhash_value")
                .field("type", "minhash")
                .field("store", false)
                .field("minhash_analyzer", "minhash_analyzer")
                .endObject()
                .endObject()
                .endObject();

        runner.createMapping(index, mappingBuilder);

        final IndexResponse indexResponse = runner.insert(index, "1",
                "{\"content\":\"Not stored field test\"}");
        assertEquals(Result.CREATED, indexResponse.getResult());
        runner.refresh();

        // Document should exist but field won't be stored
        final GetResponse response = runner.client().prepareGet(index, "1")
                .execute()
                .actionGet();

        assertTrue(response.isExists());
    }

    public void test_bitStringEncoding() throws Exception {
        final String index = "test_bitstring";

        final String indexSettings = "{\"index\":{\"analysis\":{" +
                "\"analyzer\":{\"minhash_analyzer\":{\"type\":\"custom\",\"tokenizer\":\"standard\",\"filter\":[\"minhash\"]}}}}}";

        runner.createIndex(index, Settings.builder()
                .loadFromSource(indexSettings, XContentType.JSON).build());
        runner.ensureYellow(index);

        // Create mapping with bit_string=true
        final XContentBuilder mappingBuilder = XContentFactory.jsonBuilder()
                .startObject()
                .startObject("properties")
                .startObject("content")
                .field("type", "text")
                .field("copy_to", "minhash_value")
                .endObject()
                .startObject("minhash_value")
                .field("type", "minhash")
                .field("bit_string", true)
                .field("minhash_analyzer", "minhash_analyzer")
                .endObject()
                .endObject()
                .endObject();

        runner.createMapping(index, mappingBuilder);

        final IndexResponse indexResponse = runner.insert(index, "1",
                "{\"content\":\"Binary string encoding test\"}");
        assertEquals(Result.CREATED, indexResponse.getResult());
        runner.refresh();

        final GetResponse response = runner.client().prepareGet(index, "1")
                .setStoredFields("minhash_value")
                .execute()
                .actionGet();

        assertTrue(response.isExists());
        final DocumentField field = response.getField("minhash_value");
        assertNotNull(field);
        final String value = (String) field.getValue();
        assertNotNull(value);

        // Verify it's a binary string (contains only 0s and 1s)
        assertTrue(value.matches("[01]+"));
    }

    public void test_base64Encoding() throws Exception {
        final String index = "test_base64";

        final String indexSettings = "{\"index\":{\"analysis\":{" +
                "\"analyzer\":{\"minhash_analyzer\":{\"type\":\"custom\",\"tokenizer\":\"standard\",\"filter\":[\"minhash\"]}}}}}";

        runner.createIndex(index, Settings.builder()
                .loadFromSource(indexSettings, XContentType.JSON).build());
        runner.ensureYellow(index);

        // Create mapping with bit_string=false (default, base64 encoding)
        final XContentBuilder mappingBuilder = XContentFactory.jsonBuilder()
                .startObject()
                .startObject("properties")
                .startObject("content")
                .field("type", "text")
                .field("copy_to", "minhash_value")
                .endObject()
                .startObject("minhash_value")
                .field("type", "minhash")
                .field("bit_string", false)
                .field("minhash_analyzer", "minhash_analyzer")
                .endObject()
                .endObject()
                .endObject();

        runner.createMapping(index, mappingBuilder);

        final IndexResponse indexResponse = runner.insert(index, "1",
                "{\"content\":\"Base64 encoding test\"}");
        assertEquals(Result.CREATED, indexResponse.getResult());
        runner.refresh();

        final GetResponse response = runner.client().prepareGet(index, "1")
                .setStoredFields("minhash_value")
                .execute()
                .actionGet();

        assertTrue(response.isExists());
        final DocumentField field = response.getField("minhash_value");
        assertNotNull(field);
        final String value = (String) field.getValue();
        assertNotNull(value);

        // Verify it's valid base64
        try {
            Base64.getDecoder().decode(value);
        } catch (IllegalArgumentException e) {
            fail("Value is not valid base64: " + value);
        }
    }

    public void test_nullValueHandling() throws Exception {
        final String index = "test_null";

        final String indexSettings = "{\"index\":{\"analysis\":{" +
                "\"analyzer\":{\"minhash_analyzer\":{\"type\":\"custom\",\"tokenizer\":\"standard\",\"filter\":[\"minhash\"]}}}}}";

        runner.createIndex(index, Settings.builder()
                .loadFromSource(indexSettings, XContentType.JSON).build());
        runner.ensureYellow(index);

        // Create mapping with null_value
        final XContentBuilder mappingBuilder = XContentFactory.jsonBuilder()
                .startObject()
                .startObject("properties")
                .startObject("content")
                .field("type", "text")
                .field("copy_to", "minhash_value")
                .endObject()
                .startObject("minhash_value")
                .field("type", "minhash")
                .field("null_value", "default_value")
                .field("minhash_analyzer", "minhash_analyzer")
                .endObject()
                .endObject()
                .endObject();

        runner.createMapping(index, mappingBuilder);

        // Index document with explicit null
        final IndexResponse indexResponse = runner.insert(index, "1",
                "{\"content\":null}");
        assertEquals(Result.CREATED, indexResponse.getResult());
        runner.refresh();

        final GetResponse response = runner.client().prepareGet(index, "1")
                .setStoredFields("minhash_value")
                .execute()
                .actionGet();

        assertTrue(response.isExists());
        // Since null_value is set, the field should exist with a computed hash
        final DocumentField field = response.getField("minhash_value");
        assertNotNull(field);
    }

    public void test_docValues() throws Exception {
        final String index = "test_docvalues";

        final String indexSettings = "{\"index\":{\"analysis\":{" +
                "\"analyzer\":{\"minhash_analyzer\":{\"type\":\"custom\",\"tokenizer\":\"standard\",\"filter\":[\"minhash\"]}}}}}";

        runner.createIndex(index, Settings.builder()
                .loadFromSource(indexSettings, XContentType.JSON).build());
        runner.ensureYellow(index);

        // Create mapping with doc values enabled
        final XContentBuilder mappingBuilder = XContentFactory.jsonBuilder()
                .startObject()
                .startObject("properties")
                .startObject("content")
                .field("type", "text")
                .field("copy_to", "minhash_value")
                .endObject()
                .startObject("minhash_value")
                .field("type", "minhash")
                .field("doc_values", true)
                .field("minhash_analyzer", "minhash_analyzer")
                .endObject()
                .endObject()
                .endObject();

        runner.createMapping(index, mappingBuilder);

        final IndexResponse indexResponse = runner.insert(index, "1",
                "{\"content\":\"Doc values test\"}");
        assertEquals(Result.CREATED, indexResponse.getResult());
        runner.refresh();

        final GetResponse response = runner.client().prepareGet(index, "1")
                .setStoredFields("minhash_value")
                .execute()
                .actionGet();

        assertTrue(response.isExists());
        assertNotNull(response.getField("minhash_value"));
    }

    public void test_multipleDocumentsSameContent() throws Exception {
        final String index = "test_same_content";

        final String indexSettings = "{\"index\":{\"analysis\":{" +
                "\"analyzer\":{\"minhash_analyzer\":{\"type\":\"custom\",\"tokenizer\":\"standard\",\"filter\":[\"minhash\"]}}}}}";

        runner.createIndex(index, Settings.builder()
                .loadFromSource(indexSettings, XContentType.JSON).build());
        runner.ensureYellow(index);

        final XContentBuilder mappingBuilder = XContentFactory.jsonBuilder()
                .startObject()
                .startObject("properties")
                .startObject("content")
                .field("type", "text")
                .field("copy_to", "minhash_value")
                .endObject()
                .startObject("minhash_value")
                .field("type", "minhash")
                .field("minhash_analyzer", "minhash_analyzer")
                .endObject()
                .endObject()
                .endObject();

        runner.createMapping(index, mappingBuilder);

        // Index multiple documents with same content
        final String content = "Identical content for testing";
        runner.insert(index, "1", "{\"content\":\"" + content + "\"}");
        runner.insert(index, "2", "{\"content\":\"" + content + "\"}");
        runner.insert(index, "3", "{\"content\":\"" + content + "\"}");
        runner.refresh();

        // Get all documents and verify they have same hash
        final GetResponse response1 = runner.client().prepareGet(index, "1")
                .setStoredFields("minhash_value").execute().actionGet();
        final GetResponse response2 = runner.client().prepareGet(index, "2")
                .setStoredFields("minhash_value").execute().actionGet();
        final GetResponse response3 = runner.client().prepareGet(index, "3")
                .setStoredFields("minhash_value").execute().actionGet();

        assertTrue(response1.isExists());
        assertTrue(response2.isExists());
        assertTrue(response3.isExists());

        final String hash1 = (String) response1.getField("minhash_value").getValue();
        final String hash2 = (String) response2.getField("minhash_value").getValue();
        final String hash3 = (String) response3.getField("minhash_value").getValue();

        // All hashes should be identical
        assertEquals(hash1, hash2);
        assertEquals(hash2, hash3);
    }

    public void test_differentContentsDifferentHashes() throws Exception {
        final String index = "test_different_content";

        final String indexSettings = "{\"index\":{\"analysis\":{" +
                "\"analyzer\":{\"minhash_analyzer\":{\"type\":\"custom\",\"tokenizer\":\"standard\",\"filter\":[\"minhash\"]}}}}}";

        runner.createIndex(index, Settings.builder()
                .loadFromSource(indexSettings, XContentType.JSON).build());
        runner.ensureYellow(index);

        final XContentBuilder mappingBuilder = XContentFactory.jsonBuilder()
                .startObject()
                .startObject("properties")
                .startObject("content")
                .field("type", "text")
                .field("copy_to", "minhash_value")
                .endObject()
                .startObject("minhash_value")
                .field("type", "minhash")
                .field("minhash_analyzer", "minhash_analyzer")
                .endObject()
                .endObject()
                .endObject();

        runner.createMapping(index, mappingBuilder);

        // Index documents with different content
        runner.insert(index, "1", "{\"content\":\"The quick brown fox\"}");
        runner.insert(index, "2", "{\"content\":\"Jumps over the lazy dog\"}");
        runner.insert(index, "3", "{\"content\":\"Completely different text\"}");
        runner.refresh();

        // Get all documents
        final GetResponse response1 = runner.client().prepareGet(index, "1")
                .setStoredFields("minhash_value").execute().actionGet();
        final GetResponse response2 = runner.client().prepareGet(index, "2")
                .setStoredFields("minhash_value").execute().actionGet();
        final GetResponse response3 = runner.client().prepareGet(index, "3")
                .setStoredFields("minhash_value").execute().actionGet();

        final String hash1 = (String) response1.getField("minhash_value").getValue();
        final String hash2 = (String) response2.getField("minhash_value").getValue();
        final String hash3 = (String) response3.getField("minhash_value").getValue();

        // All hashes should be different
        assertFalse(hash1.equals(hash2));
        assertFalse(hash2.equals(hash3));
        assertFalse(hash1.equals(hash3));
    }

    public void test_copyBitsToDeprecated() throws Exception {
        final String index = "test_copy_bits";

        final String indexSettings = "{\"index\":{\"analysis\":{" +
                "\"analyzer\":{\"minhash_analyzer\":{\"type\":\"custom\",\"tokenizer\":\"standard\",\"filter\":[\"minhash\"]}}}}}";

        runner.createIndex(index, Settings.builder()
                .loadFromSource(indexSettings, XContentType.JSON).build());
        runner.ensureYellow(index);

        // Create mapping with deprecated copy_bits_to
        final XContentBuilder mappingBuilder = XContentFactory.jsonBuilder()
                .startObject()
                .startObject("properties")
                .startObject("content")
                .field("type", "text")
                .field("copy_to", "minhash_value")
                .endObject()
                .startObject("minhash_value")
                .field("type", "minhash")
                .field("minhash_analyzer", "minhash_analyzer")
                .field("copy_bits_to", "bits_field")
                .endObject()
                .startObject("bits_field")
                .field("type", "keyword")
                .endObject()
                .endObject()
                .endObject();

        runner.createMapping(index, mappingBuilder);

        final IndexResponse indexResponse = runner.insert(index, "1",
                "{\"content\":\"Testing deprecated copy_bits_to\"}");
        assertEquals(Result.CREATED, indexResponse.getResult());
        runner.refresh();

        final GetResponse response = runner.client().prepareGet(index, "1")
                .setStoredFields("minhash_value")
                .execute()
                .actionGet();

        assertTrue(response.isExists());
        assertNotNull(response.getField("minhash_value"));
    }

    public void test_multipleMinHashFields() throws Exception {
        final String index = "test_multiple_fields";

        final String indexSettings = "{\"index\":{\"analysis\":{" +
                "\"analyzer\":{" +
                "\"analyzer1\":{\"type\":\"custom\",\"tokenizer\":\"standard\",\"filter\":[\"minhash\"]}," +
                "\"analyzer2\":{\"type\":\"custom\",\"tokenizer\":\"standard\",\"filter\":[\"custom_minhash\"]}" +
                "}," +
                "\"filter\":{" +
                "\"custom_minhash\":{\"type\":\"minhash\",\"seed\":1000}" +
                "}}}}";

        runner.createIndex(index, Settings.builder()
                .loadFromSource(indexSettings, XContentType.JSON).build());
        runner.ensureYellow(index);

        // Create mapping with multiple minhash fields
        final XContentBuilder mappingBuilder = XContentFactory.jsonBuilder()
                .startObject()
                .startObject("properties")
                .startObject("content")
                .field("type", "text")
                .field("copy_to", Lists.newArrayList("minhash1", "minhash2"))
                .endObject()
                .startObject("minhash1")
                .field("type", "minhash")
                .field("minhash_analyzer", "analyzer1")
                .endObject()
                .startObject("minhash2")
                .field("type", "minhash")
                .field("minhash_analyzer", "analyzer2")
                .endObject()
                .endObject()
                .endObject();

        runner.createMapping(index, mappingBuilder);

        final IndexResponse indexResponse = runner.insert(index, "1",
                "{\"content\":\"Testing multiple minhash fields\"}");
        assertEquals(Result.CREATED, indexResponse.getResult());
        runner.refresh();

        final GetResponse response = runner.client().prepareGet(index, "1")
                .setStoredFields(new String[] { "minhash1", "minhash2" })
                .execute()
                .actionGet();

        assertTrue(response.isExists());
        assertNotNull(response.getField("minhash1"));
        assertNotNull(response.getField("minhash2"));

        // Different analyzers should produce different hashes
        final String hash1 = (String) response.getField("minhash1").getValue();
        final String hash2 = (String) response.getField("minhash2").getValue();
        assertFalse(hash1.equals(hash2));
    }

    public void test_parseCopyBitsFieldsSingle() {
        // Test parsing single value
        final String singleValue = "target_field";
        final String[] result = MinHashFieldMapper.parseCopyBitsFields(singleValue);
        assertNotNull(result);
        assertEquals(1, result.length);
        assertEquals("target_field", result[0]);
    }

    public void test_parseCopyBitsFieldsArray() {
        // Test parsing array
        final java.util.List<String> arrayValue = java.util.Arrays.asList("field1", "field2", "field3");
        final String[] result = MinHashFieldMapper.parseCopyBitsFields(arrayValue);
        assertNotNull(result);
        assertEquals(3, result.length);
        assertEquals("field1", result[0]);
        assertEquals("field2", result[1]);
        assertEquals("field3", result[2]);
    }

    public void test_emptyContent() throws Exception {
        final String index = "test_empty_content";

        final String indexSettings = "{\"index\":{\"analysis\":{" +
                "\"analyzer\":{\"minhash_analyzer\":{\"type\":\"custom\",\"tokenizer\":\"standard\",\"filter\":[\"minhash\"]}}}}}";

        runner.createIndex(index, Settings.builder()
                .loadFromSource(indexSettings, XContentType.JSON).build());
        runner.ensureYellow(index);

        final XContentBuilder mappingBuilder = XContentFactory.jsonBuilder()
                .startObject()
                .startObject("properties")
                .startObject("content")
                .field("type", "text")
                .field("copy_to", "minhash_value")
                .endObject()
                .startObject("minhash_value")
                .field("type", "minhash")
                .field("minhash_analyzer", "minhash_analyzer")
                .endObject()
                .endObject()
                .endObject();

        runner.createMapping(index, mappingBuilder);

        // Index document with empty content
        final IndexResponse indexResponse = runner.insert(index, "1", "{\"content\":\"\"}");
        assertEquals(Result.CREATED, indexResponse.getResult());
        runner.refresh();

        final GetResponse response = runner.client().prepareGet(index, "1")
                .execute()
                .actionGet();

        assertTrue(response.isExists());
    }

    public void test_valuesWithoutTokensDifferPerDocument() throws Exception {
        final String index = "test_no_tokens";
        createIndexWithMinHashField(index, 1, true);

        runner.insert(index, "1", "{\"content\":\"\"}");
        runner.insert(index, "2", "{\"content\":\"\"}");
        runner.insert(index, "3", "{\"content\":\"   \"}");
        runner.insert(index, "4", "{\"content\":\"... !!!\"}");
        // every element is without tokens: the field has to stay single valued
        runner.insert(index, "5", "{\"content\":[\"\",\"...\"]}");
        runner.insert(index, "6", "{\"content\":\"same words\"}");
        runner.insert(index, "7", "{\"content\":\"same words\"}");
        runner.refresh();

        final Set<String> values = new HashSet<>();
        for (final String id : new String[] { "1", "2", "3", "4", "5" }) {
            final List<String> signatures = getSignatures(index, id);
            assertEquals(id, 1, signatures.size());
            assertEquals(128, signatures.get(0).length());
            assertFalse(id, signatures.get(0).matches("1+"));
            values.add(signatures.get(0));
        }
        assertEquals(5, values.size());
        assertEquals(getSignatures(index, "6"), getSignatures(index, "7"));

        final SearchResponse response =
                runner.client().prepareSearch(index).setCollapse(new CollapseBuilder("minhash_value")).setSize(10).get();
        assertEquals(0, response.getFailedShards());
        assertEquals(6, response.getHits().getHits().length);
    }

    public void test_valueWithoutTokensDependsOnlyOnId() throws Exception {
        final String index = "test_no_tokens_stable";
        createIndexWithMinHashField(index, 1, true);

        runner.insert(index, "1", "{\"content\":\"\"}");
        runner.refresh();
        final List<String> empty = getSignatures(index, "1");
        assertFalse(empty.get(0).matches("1+"));

        runner.client().prepareUpdate(index, "1").setDoc("{\"num\":1}", XContentType.JSON).get();
        runner.refresh();
        assertEquals(empty, getSignatures(index, "1"));

        runner.client().prepareUpdate(index, "1").setDoc("{\"content\":\"real words\"}", XContentType.JSON).get();
        runner.insert(index, "2", "{\"content\":\"real words\"}");
        runner.refresh();
        assertEquals(getSignatures(index, "2"), getSignatures(index, "1"));

        runner.client().prepareIndex(index).setId("1").setSource("{\"content\":\"...\",\"num\":2}", XContentType.JSON).get();
        runner.refresh();
        assertEquals(empty, getSignatures(index, "1"));
    }

    public void test_longValueWithoutTokens() throws Exception {
        final String index = "test_no_tokens_long";
        createIndexWithMinHashField(index, 3, true);

        runner.insert(index, "1", "{\"content\":\"\"}");
        runner.insert(index, "2", "{\"content\":\"\"}");
        runner.refresh();

        final String value1 = getSignatures(index, "1").get(0);
        final String value2 = getSignatures(index, "2").get(0);
        assertEquals(384, value1.length());
        assertEquals(384, value2.length());
        assertFalse(value1.equals(value2));
        // the tail is filled as well as the head
        assertFalse(value1.substring(256).matches("0+|1+"));
    }

    public void test_base64ValueWithoutTokens() throws Exception {
        final String index = "test_no_tokens_base64";
        createIndexWithMinHashField(index, 1, false);

        runner.insert(index, "1", "{\"content\":\"\"}");
        runner.insert(index, "2", "{\"content\":\"\"}");
        runner.refresh();

        final String value1 = getSignatures(index, "1").get(0);
        final String value2 = getSignatures(index, "2").get(0);
        assertFalse(value1.equals(value2));

        final byte[] allBitsSet = new byte[16];
        Arrays.fill(allBitsSet, (byte) 0xff);
        for (final String value : new String[] { value1, value2 }) {
            final byte[] bytes = Base64.getDecoder().decode(value);
            assertEquals(16, bytes.length);
            assertFalse(value, Arrays.equals(allBitsSet, bytes));
        }
    }

    public void test_singleValueSignatureUnchanged() throws Exception {
        createIndexWithMinHashField("test_single_bits", 1, true);
        createIndexWithMinHashField("test_single_base64", 1, false);

        for (final String index : new String[] { "test_single_bits", "test_single_base64" }) {
            runner.insert(index, "1", json("content", TEXT));
            runner.insert(index, "2", json("content", "..."));
            runner.insert(index, "3", json("content", new String[] { TEXT }));
        }
        runner.refresh();

        for (final String id : new String[] { "1", "3" }) {
            assertSignature("test_single_bits", id, TEXT_BITS);
            assertSignature("test_single_base64", id, TEXT_BASE64);
        }
        assertSignature("test_single_bits", "2", NO_TOKEN_BITS);
        assertSignature("test_single_base64", "2", NO_TOKEN_BASE64);
    }

    public void test_arrayMakesOneSignature() throws Exception {
        final String index = "test_array";
        createIndexWithMinHashField(index, 1, true);

        runner.insert(index, "1", json("content", TEXT_CHUNKS));
        runner.insert(index, "2", json("minhash_value", TEXT_CHUNKS));
        runner.refresh();

        assertSignature(index, "1", TEXT_BITS);
        assertSignature(index, "2", TEXT_BITS);
    }

    public void test_copyToJoinsValuesPerLuceneDocument() throws Exception {
        final String index = "test_copy_to_join";
        runner.createIndex(index, Settings.builder()
                .loadFromSource("{\"index\":{\"analysis\":{\"analyzer\":{\"minhash_analyzer\":"
                        + "{\"type\":\"custom\",\"tokenizer\":\"standard\",\"filter\":[\"minhash\"]}}}}}", XContentType.JSON)
                .build());
        final String minhash = "{\"type\":\"minhash\",\"minhash_analyzer\":\"minhash_analyzer\"}";
        runner.createMapping(index, "{\"properties\":{"
                + "\"title\":{\"type\":\"text\",\"copy_to\":\"minhash_value\"},"
                + "\"content\":{\"type\":\"text\",\"copy_to\":\"minhash_value\",\"fields\":{\"minhash\":" + minhash + "}},"
                + "\"minhash_value\":" + minhash + ","
                + "\"all_value\":" + minhash + ","
                + "\"sections\":{\"type\":\"nested\",\"properties\":{"
                + "\"body\":{\"type\":\"text\",\"copy_to\":[\"sections.value\",\"all_value\"]},"
                + "\"value\":" + minhash + "}}}}");

        runner.insert(index, "1", "{\"title\":\"foo\",\"content\":[\"bar\",\"baz qux\"]}");
        runner.insert(index, "2", "{\"sections\":[{\"body\":[\"alpha \",\"beta\"]},{\"body\":[\"gam\",\"ma\"]}]}");
        // references: one value each
        runner.insert(index, "title", json("title", "foobarbaz qux"));
        runner.insert(index, "content", json("title", "barbaz qux"));
        runner.insert(index, "alpha", json("title", "alpha beta"));
        runner.insert(index, "gamma", json("title", "gamma"));
        runner.insert(index, "all", json("title", "alpha betagamma"));
        runner.refresh();

        assertEquals(getDocValues(index, "title", "minhash_value"), getDocValues(index, "1", "minhash_value"));
        assertEquals(getDocValues(index, "content", "minhash_value"), getDocValues(index, "1", "content.minhash"));
        assertEquals(getDocValues(index, "all", "minhash_value"), getDocValues(index, "2", "all_value"));

        final SearchResponse response = runner.client()
                .prepareSearch(index)
                .setSize(0)
                .addAggregation(AggregationBuilders.nested("sections", "sections")
                        .subAggregation(AggregationBuilders.terms("values").field("sections.value")))
                .get();
        final Terms terms = ((Nested) response.getAggregations().get("sections")).getAggregations().get("values");
        final Map<String, Long> counts = new HashMap<>();
        terms.getBuckets().forEach(bucket -> counts.put(bucket.getKeyAsString(), bucket.getDocCount()));
        final Map<String, Long> expected = new HashMap<>();
        expected.put(getDocValues(index, "alpha", "minhash_value").get(0), 1L);
        expected.put(getDocValues(index, "gamma", "minhash_value").get(0), 1L);
        assertEquals(expected, counts);
    }

    public void test_collapseAggregationAndSortOverChunkedCopies() throws Exception {
        final String index = "test_chunked_copies";
        createIndexWithMinHashField(index, 1, true);

        final String other = "Fess is an open source enterprise search server.";
        runner.insert(index, "1", json("content", TEXT_CHUNKS));
        runner.insert(index, "2", json("content", TEXT));
        runner.insert(index, "3", json("content", new String[] { "Fess is an open source ", "enterprise search server." }));
        runner.insert(index, "4", json("content", other));
        // shares a chunk with document 1 without being a duplicate of it
        runner.insert(index, "5", json("content", TEXT_CHUNKS[1]));
        runner.refresh();

        final String otherBits = getDocValues(index, "4", "minhash_value").get(0);
        final String chunkBits = getDocValues(index, "5", "minhash_value").get(0);

        final SearchResponse collapsed =
                runner.client().prepareSearch(index).setCollapse(new CollapseBuilder("minhash_value")).setSize(10).get();
        assertEquals(0, collapsed.getFailedShards());
        assertEquals(3, collapsed.getHits().getHits().length);

        final SearchResponse aggregated = runner.client()
                .prepareSearch(index)
                .setSize(0)
                .addAggregation(AggregationBuilders.terms("values").field("minhash_value"))
                .get();
        final Map<String, Long> counts = new HashMap<>();
        ((Terms) aggregated.getAggregations().get("values")).getBuckets()
                .forEach(bucket -> counts.put(bucket.getKeyAsString(), bucket.getDocCount()));
        final Map<String, Long> expected = new HashMap<>();
        expected.put(TEXT_BITS, 2L);
        expected.put(otherBits, 2L);
        expected.put(chunkBits, 1L);
        assertEquals(expected, counts);

        final SearchResponse sorted =
                runner.client().prepareSearch(index).addSort("minhash_value", SortOrder.ASC).setSize(10).get();
        final List<String> sortValues = new ArrayList<>();
        for (final SearchHit hit : sorted.getHits().getHits()) {
            sortValues.add((String) hit.getSortValues()[0]);
        }
        final List<String> expectedSortValues = new ArrayList<>(Arrays.asList(TEXT_BITS, TEXT_BITS, otherBits, otherBits, chunkBits));
        Collections.sort(expectedSortValues);
        assertEquals(expectedSortValues, sortValues);
    }

    public void test_arrayWithoutTokensAndNulls() throws Exception {
        final String index = "test_array_no_tokens";
        createIndexWithMinHashField(index, 1, true);

        runner.insert(index, "2", json("content", new String[] { "", "...", "   " }));
        runner.insert(index, "3", json("content", new String[] { "", TEXT, "..." }));
        runner.insert(index, "4", json("content", new String[] { null, TEXT_CHUNKS[0], null, TEXT_CHUNKS[1], TEXT_CHUNKS[2] }));
        runner.insert(index, "5", json("content", new String[] { null, null }));
        runner.insert(index, "6", json("content", new String[0]));
        runner.refresh();

        assertSignature(index, "2", NO_TOKEN_BITS);
        assertSignature(index, "3", TEXT_BITS);
        assertSignature(index, "4", TEXT_BITS);
        for (final String id : new String[] { "5", "6" }) {
            assertEquals(id, Collections.emptyList(), getDocValues(index, id, "minhash_value"));
            assertEquals(id, Collections.emptyList(), getStoredValues(index, id, "minhash_value"));
        }
    }

    public void test_arrayWithNullValue() throws Exception {
        final String index = "test_array_null_value";
        runner.createIndex(index, Settings.builder()
                .loadFromSource("{\"index\":{\"analysis\":{\"analyzer\":{\"minhash_analyzer\":"
                        + "{\"type\":\"custom\",\"tokenizer\":\"standard\",\"filter\":[\"minhash\"]}}}}}", XContentType.JSON)
                .build());
        runner.createMapping(index, "{\"properties\":{\"content\":{\"type\":\"text\",\"copy_to\":\"minhash_value\"},"
                + "\"minhash_value\":{\"type\":\"minhash\",\"null_value\":\"xyz\",\"minhash_analyzer\":\"minhash_analyzer\"}}}");

        runner.insert(index, "1", json("content", new String[] { null, " and ", null }));
        runner.insert(index, "2", json("content", "xyz and xyz"));
        runner.refresh();

        final List<String> expected = getDocValues(index, "2", "minhash_value");
        assertEquals(expected, getDocValues(index, "1", "minhash_value"));
        assertEquals(expected, getStoredValues(index, "1", "minhash_value"));
    }

    public void test_indexStoreDocValuesCombinations() throws Exception {
        final String index = "test_combinations";
        runner.createIndex(index, Settings.builder()
                .loadFromSource("{\"index\":{\"analysis\":{\"analyzer\":{\"minhash_analyzer\":"
                        + "{\"type\":\"custom\",\"tokenizer\":\"standard\",\"filter\":[\"minhash\"]}}}}}", XContentType.JSON)
                .build());

        final List<String> names = new ArrayList<>();
        final StringBuilder fields = new StringBuilder();
        for (int flags = 0; flags < 8; flags++) {
            final String name = "mh" + flags;
            names.add(name);
            fields.append(",\"").append(name).append("\":{\"type\":\"minhash\",\"bit_string\":true,")
                    .append("\"minhash_analyzer\":\"minhash_analyzer\",\"index\":").append((flags & 4) != 0)
                    .append(",\"store\":").append((flags & 2) != 0)
                    .append(",\"doc_values\":").append((flags & 1) != 0).append('}');
        }
        runner.createMapping(index, "{\"properties\":{\"content\":{\"type\":\"text\",\"copy_to\":[\""
                + String.join("\",\"", names) + "\"]}" + fields + "}}");

        runner.insert(index, "1", json("content", TEXT_CHUNKS));
        runner.insert(index, "2", json("content", TEXT));
        runner.refresh();

        final List<String> signature = Collections.singletonList(TEXT_BITS);
        for (int flags = 0; flags < 8; flags++) {
            final String name = "mh" + flags;
            final boolean indexed = (flags & 4) != 0;
            final boolean stored = (flags & 2) != 0;
            final boolean docValues = (flags & 1) != 0;
            for (final String id : new String[] { "1", "2" }) {
                assertEquals(name, stored ? signature : Collections.emptyList(), getStoredValues(index, id, name));
                if (docValues) {
                    assertEquals(name, signature, getDocValues(index, id, name));
                }
            }
            if (indexed || docValues) {
                assertEquals(name, 2, countHits(index, QueryBuilders.termQuery(name, TEXT_BITS)));
            }
            assertEquals(name, flags == 0 ? 0 : 2, countHits(index, QueryBuilders.existsQuery(name)));
        }
    }

    public void test_updateAndReindexWithArray() throws Exception {
        final String index = "test_update_array";
        final String copy = "test_update_array_copy";
        createIndexWithMinHashField(index, 1, true);
        createIndexWithMinHashField(copy, 1, true);

        runner.insert(index, "1", json("content", TEXT_CHUNKS));
        // read before a refresh
        assertEquals(Collections.singletonList(TEXT_BITS), getStoredValues(index, "1", "minhash_value"));

        runner.client().prepareUpdate(index, "1").setDoc("{\"num\":1}", XContentType.JSON).get();
        runner.refresh();
        assertSignature(index, "1", TEXT_BITS);

        runner.client().prepareUpdate(index, "1").setDoc(json("content", new String[] { "Fess ", "server" }), XContentType.JSON).get();
        runner.insert(index, "2", json("content", "Fess server"));
        runner.refresh();
        assertEquals(getDocValues(index, "2", "minhash_value"), getDocValues(index, "1", "minhash_value"));
        assertEquals(1, getDocValues(index, "1", "minhash_value").size());

        runner.client().prepareIndex(index).setId("1").setSource(json("content", TEXT_CHUNKS), XContentType.JSON).get();
        runner.refresh();
        assertSignature(index, "1", TEXT_BITS);

        new ReindexRequestBuilder(runner.client(), ReindexAction.INSTANCE).source(index).destination(copy).get();
        runner.refresh();
        assertSignature(copy, "1", TEXT_BITS);
    }

    public void test_valueThatCannotBeSignedIsBadRequest() throws Exception {
        final String index = "test_cannot_sign";
        runner.createIndex(index, Settings.builder().build());
        // without minhash_analyzer, the standard analyzer leaves nothing to sign in punctuation
        runner.createMapping(index, "{\"properties\":{\"minhash_value\":{\"type\":\"minhash\"}}}");

        runner.insert(index, "1", json("minhash_value", "this"));
        try {
            runner.insert(index, "1", json("minhash_value", "!!!"));
            fail();
        } catch (final MapperParsingException e) {
            assertEquals(RestStatus.BAD_REQUEST, e.status());
            assertEquals("failed to calculate the minhash of field [minhash_value] in document with id '1'", e.getMessage());
        }
        runner.refresh();

        // the previous version is kept
        final GetResponse response = runner.client().prepareGet(index, "1").get();
        assertEquals(1L, response.getVersion());
        assertEquals("this", response.getSourceAsMap().get("minhash_value"));
    }

    private void createIndexWithMinHashField(final String index, final int bit, final boolean bitString) throws Exception {
        final String indexSettings = "{\"index\":{\"analysis\":{"
                + "\"filter\":{\"my_minhash\":{\"type\":\"minhash\",\"bit\":" + bit + ",\"size\":128}},"
                + "\"analyzer\":{\"minhash_analyzer\":{\"type\":\"custom\",\"tokenizer\":\"standard\",\"filter\":[\"my_minhash\"]}}}}}";

        runner.createIndex(index, Settings.builder().loadFromSource(indexSettings, XContentType.JSON).build());
        runner.ensureYellow(index);

        final XContentBuilder mappingBuilder = XContentFactory.jsonBuilder()
                .startObject()
                .startObject("properties")
                .startObject("content")
                .field("type", "text")
                .field("copy_to", "minhash_value")
                .endObject()
                .startObject("minhash_value")
                .field("type", "minhash")
                .field("minhash_analyzer", "minhash_analyzer");
        if (bitString) {
            mappingBuilder.field("bit_string", true);
        }
        mappingBuilder.endObject().endObject().endObject();

        runner.createMapping(index, mappingBuilder);
    }

    private List<String> getSignatures(final String index, final String id) {
        return getDocValues(index, id, "minhash_value");
    }

    private List<String> getDocValues(final String index, final String id, final String field) {
        final SearchResponse response = runner.client()
                .prepareSearch(index)
                .setQuery(QueryBuilders.idsQuery().addIds(id))
                .addDocValueField(field)
                .get();
        return toStrings(response.getHits().getAt(0).getFields().get(field));
    }

    private List<String> getStoredValues(final String index, final String id, final String field) {
        return toStrings(runner.client().prepareGet(index, id).setStoredFields(field).get().getField(field));
    }

    private List<String> toStrings(final DocumentField field) {
        final List<String> values = new ArrayList<>();
        if (field != null) {
            for (final Object value : field.getValues()) {
                values.add((String) value);
            }
        }
        return values;
    }

    private void assertSignature(final String index, final String id, final String signature) {
        assertEquals(id, Collections.singletonList(signature), getDocValues(index, id, "minhash_value"));
        assertEquals(id, Collections.singletonList(signature), getStoredValues(index, id, "minhash_value"));
    }

    private long countHits(final String index, final QueryBuilder query) {
        return runner.client().prepareSearch(index).setQuery(query).get().getHits().getTotalHits().value();
    }

    private static String json(final String field, final Object value) throws IOException {
        return XContentFactory.jsonBuilder().startObject().field(field, value).endObject().toString();
    }
}
