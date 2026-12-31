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

import static org.opensearch.common.xcontent.support.XContentMapValues.isArray;
import static org.opensearch.common.xcontent.support.XContentMapValues.nodeStringValue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.apache.lucene.document.Field;
import org.apache.lucene.document.FieldType;
import org.apache.lucene.document.StoredValue;
import org.apache.lucene.index.DocValuesType;
import org.apache.lucene.index.IndexOptions;
import org.apache.lucene.util.BytesRef;
import org.codelibs.minhash.MinHash;
import org.opensearch.common.lucene.Lucene;
import org.opensearch.core.xcontent.XContentParser;
import org.opensearch.index.analysis.NamedAnalyzer;
import org.opensearch.index.mapper.FieldMapper;
import org.opensearch.index.mapper.KeywordFieldMapper;
import org.opensearch.index.mapper.MappedFieldType;
import org.opensearch.index.mapper.Mapper;
import org.opensearch.index.mapper.Mapper.TypeParser.ParserContext;
import org.opensearch.index.mapper.MapperParsingException;
import org.opensearch.index.mapper.ParametrizedFieldMapper;
import org.opensearch.index.mapper.ParseContext;

import com.google.common.hash.Hashing;

public class MinHashFieldMapper extends ParametrizedFieldMapper {

    public static final String CONTENT_TYPE = "minhash";

    public static class Defaults {
        public static final FieldType FIELD_TYPE = new FieldType();

        static {
            FIELD_TYPE.setTokenized(false);
            FIELD_TYPE.setOmitNorms(true);
            FIELD_TYPE.setIndexOptions(IndexOptions.DOCS);
            FIELD_TYPE.freeze();
        }
    }

    /**
     * The field of one Lucene document. It collects all values the document gives the mapper
     * and holds a single signature of their concatenation, calculated when the field is read,
     * that is, after the values have been added.
     */
    public static class MinHashField extends Field {

        private final NamedAnalyzer analyzer;

        private final boolean bitString;

        private final String id;

        private final List<String> values = new ArrayList<>(1);

        private BytesRef signature;

        public MinHashField(final String field, final FieldType ft,
                final NamedAnalyzer analyzer, final boolean bitString,
                final String id) {
            super(field, new BytesRef(), ft);
            this.analyzer = analyzer;
            this.bitString = bitString;
            this.id = id;
        }

        private void addValue(final String value) {
            values.add(value);
            signature = null;
        }

        @Override
        public BytesRef binaryValue() {
            if (signature == null) {
                signature = calculateSignature();
            }
            return signature;
        }

        @Override
        public StoredValue storedValue() {
            // Field.storedValue() does not go through binaryValue()
            return fieldType().stored() ? new StoredValue(binaryValue()) : null;
        }

        private BytesRef calculateSignature() {
            try {
                byte[] minhashValue = MinHash.calculate(analyzer, String.join("", values));
                // Every input without tokens gets the same value, which would make unrelated
                // documents look like duplicates, so derive the value from the document id.
                if (minhashValue != null && Arrays.equals(minhashValue, MinHash.calculate(analyzer, ""))) {
                    minhashValue = hashId(id, minhashValue.length);
                }
                return new BytesRef(bitString ? MinHash.toBinaryString(minhashValue)
                        : Base64.getEncoder().encodeToString(minhashValue));
            } catch (final IOException | RuntimeException e) {
                // Lucene reads the field after parsing, so report a failure as parsing would
                throw new MapperParsingException("failed to calculate the minhash of field [{}] in document with id '{}'",
                        e, name(), id);
            }
        }
    }

    private static MinHashFieldMapper toType(final FieldMapper in) {
        return (MinHashFieldMapper) in;
    }

    public static class Builder extends ParametrizedFieldMapper.Builder {

        private final Parameter<Boolean> indexed = Parameter
                .indexParam(m -> toType(m).indexed, true);

        private final Parameter<Boolean> hasDocValues = Parameter
                .docValuesParam(m -> toType(m).hasDocValues, true);

        private final Parameter<Boolean> stored = Parameter
                .storeParam(m -> toType(m).stored, true);

        private final Parameter<String> nullValue = Parameter.stringParam(
                "null_value", false, m -> toType(m).nullValue, null);

        private final Parameter<Boolean> bitString = Parameter.boolParam(
                "bit_string", false, m -> toType(m).bitString, false);

        private final Parameter<Map<String, String>> meta = Parameter
                .metaParam();

        private final Parameter<String> minhashAnalyzer = Parameter
                .stringParam("minhash_analyzer", true, m -> {
                    final NamedAnalyzer minhashAnalyzer = toType(
                            m).minhashAnalyzer;
                    if (minhashAnalyzer != null) {
                        return minhashAnalyzer.name();
                    }
                    return "standard";
                }, "standard");

        @Deprecated
        private final Parameter<String[]> copyBitsTo = new Parameter<>(
                "copy_bits_to", true, () -> new String[0],
                (n, c, o) -> parseCopyBitsFields(o), m -> new String[0]);

        private final ParserContext parserContext;

        private NamedAnalyzer mergedAnalyzer;

        private KeywordFieldMapper.Builder keywordFieldBuilder;

        public Builder(final String name,
                final ParserContext parserContext, final KeywordFieldMapper.Builder keywordFieldBuilder) {
            super(name);
            this.parserContext = parserContext;
            this.keywordFieldBuilder = keywordFieldBuilder;
        }

        @Override
        public List<Parameter<?>> getParameters() {
            return Arrays.asList(meta, indexed, stored, hasDocValues, nullValue,
                    bitString, minhashAnalyzer, copyBitsTo);
        }

        @Override
        public Builder init(final FieldMapper initializer) {
            super.init(initializer);
            if (initializer instanceof MinHashFieldMapper) {
                final MinHashFieldMapper mapper = (MinHashFieldMapper) initializer;
                this.indexed.setValue(mapper.indexed);
                this.hasDocValues.setValue(mapper.hasDocValues);
                this.nullValue.setValue(mapper.nullValue);
                this.bitString.setValue(mapper.bitString);
                this.mergedAnalyzer = mapper.minhashAnalyzer;
                this.keywordFieldBuilder = mapper.keywordFieldBuilder;
            }
            return this;
        }

        public Builder minhashAnalyzer(final NamedAnalyzer minhashAnalyzer) {
            this.mergedAnalyzer = minhashAnalyzer;
            return this;
        }

        private NamedAnalyzer minhashAnalyzer() {
            if (mergedAnalyzer != null) {
                return mergedAnalyzer;
            }
            if (parserContext != null) {
                return parserContext.getIndexAnalyzers()
                        .get(minhashAnalyzer.getValue());
            }
            return null;
        }

        private KeywordFieldMapper.KeywordFieldType buildFieldType(
                final BuilderContext context, final FieldType fieldType) {
            final NamedAnalyzer normalizer = Lucene.KEYWORD_ANALYZER;
            final NamedAnalyzer searchAnalyzer = Lucene.KEYWORD_ANALYZER;
            return new KeywordFieldMapper.KeywordFieldType(
                    buildFullName(context), fieldType, normalizer,
                    searchAnalyzer, keywordFieldBuilder);
        }

        @Override
        public MinHashFieldMapper build(final BuilderContext context) {
            final FieldType fieldtype = new FieldType(
                    MinHashFieldMapper.Defaults.FIELD_TYPE);
            fieldtype.setIndexOptions(
                    indexed.getValue() ? IndexOptions.DOCS : IndexOptions.NONE);
            fieldtype.setStored(this.stored.getValue());
            return new MinHashFieldMapper(name, fieldtype,
                    buildFieldType(context, fieldtype),
                    multiFieldsBuilder.build(this, context), copyTo.build(),
                    this, minhashAnalyzer(), keywordFieldBuilder);
        }
    }

    public static class TypeParser implements Mapper.TypeParser {
        @Override
        public MinHashFieldMapper.Builder parse(final String name,
                final Map<String, Object> node,
                final ParserContext parserContext)
                throws MapperParsingException {
            final Map<String, Object> keywordNode = new HashMap<>(node);
            keywordNode.remove("minhash_analyzer");
            keywordNode.remove("copy_bits_to");
            keywordNode.remove("bit_string");
            final KeywordFieldMapper.Builder keywordFieldBuilder = (KeywordFieldMapper.Builder) KeywordFieldMapper.PARSER
                    .parse(name, keywordNode, parserContext);

            final MinHashFieldMapper.Builder builder = new MinHashFieldMapper.Builder(
                    name, parserContext, keywordFieldBuilder);
            builder.parse(name, parserContext, node);
            return builder;
        }
    }

    @Deprecated
    public static String[] parseCopyBitsFields(final Object propNode) {
        if (isArray(propNode)) {
            @SuppressWarnings("unchecked")
            final List<Object> nodeList = (List<Object>) propNode;
            return nodeList.stream().map(o -> nodeStringValue(o, null))
                    .filter(s -> s != null).toArray(n -> new String[n]);
        }
        return new String[] { nodeStringValue(propNode, null) };
    }

    private final boolean indexed;

    private final boolean stored;

    private final boolean hasDocValues;

    private final String nullValue;

    private final boolean bitString;

    private final NamedAnalyzer minhashAnalyzer;

    private final FieldType fieldType;

    private final KeywordFieldMapper.Builder keywordFieldBuilder;

    protected MinHashFieldMapper(final String simpleName,
            final FieldType fieldType, final MappedFieldType mappedFieldType,
            final MultiFields multiFields, final CopyTo copyTo,
            final Builder builder, final NamedAnalyzer minhashAnalyzer,
            final KeywordFieldMapper.Builder keywordFieldBuilder) {
        super(simpleName, mappedFieldType, multiFields, copyTo);
        this.indexed = builder.indexed.getValue();
        this.stored = builder.stored.getValue();
        this.hasDocValues = builder.hasDocValues.getValue();
        this.nullValue = builder.nullValue.getValue();
        this.bitString = builder.bitString.getValue();
        this.minhashAnalyzer = minhashAnalyzer;
        // a copy: the given one belongs to the mapped field type as well
        this.fieldType = new FieldType(fieldType);
        this.fieldType.setDocValuesType(hasDocValues ? DocValuesType.SORTED_SET : DocValuesType.NONE);
        this.fieldType.freeze();
        this.keywordFieldBuilder = keywordFieldBuilder;
    }

    @Override
    protected void parseCreateField(final ParseContext context)
            throws IOException {
        if (!indexed && !stored && !hasDocValues) {
            return;
        }

        String value;
        final XContentParser parser = context.parser();
        if (parser.currentToken() == XContentParser.Token.VALUE_NULL) {
            value = nullValue;
        } else {
            value = parser.textOrNull();
        }

        if (value == null) {
            return;
        }

        // one field for each Lucene document, however many values the document has
        MinHashField field = (MinHashField) context.doc().getByKey(fieldType().name());
        if (field == null) {
            field = new MinHashField(fieldType().name(), fieldType, minhashAnalyzer,
                    bitString, context.sourceToParse().id());
            context.doc().addWithKey(fieldType().name(), field);

            if (!hasDocValues) {
                createFieldNamesField(context);
            }
        }
        field.addValue(value);
    }

    private static byte[] hashId(final String id, final int length) {
        final byte[] value = new byte[length];
        for (int seed = 0, offset = 0; offset < length; seed++) {
            final byte[] hash = Hashing.murmur3_128(seed).hashString(id, StandardCharsets.UTF_8).asBytes();
            final int size = Math.min(hash.length, length - offset);
            System.arraycopy(hash, 0, value, offset, size);
            offset += size;
        }
        return value;
    }

    @Override
    public ParametrizedFieldMapper.Builder getMergeBuilder() {
        return new MinHashFieldMapper.Builder(simpleName(), null, null).init(this);
    }

    @Override
    protected String contentType() {
        return CONTENT_TYPE;
    }
}
