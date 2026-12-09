package org.cardanofoundation.lob.app.blockchain_common.service_assistance;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Map;

import lombok.extern.slf4j.Slf4j;

import org.springframework.lang.Nullable;

import com.bloxbean.cardano.client.metadata.MetadataBuilder;
import com.bloxbean.cardano.client.metadata.MetadataMap;

import org.cardanofoundation.lob.app.support.calc.BigDecimals;

/**
 * The label-1447 manifest of a report (API3), shared by both tiers.
 *
 * <p>Lifted out of {@code blockchain_publisher}'s {@code API3MetadataSerialiser} so the API tier can
 * build the exact manifest an attested report will be published under, freeze its bytes and have the
 * wallet sign over them — the same move {@code DocumentMetadataSerialiser} made for documents. The
 * plain (unattested) path still goes through {@code API3MetadataSerialiser}, which now delegates here;
 * {@code CborCharacterizationTest} pins that its bytes did not change.
 *
 * <p>Only the {@code metadata} header differs between the two paths: plain reports keep the dispatch-time
 * {@link L1MetadataSections#metadataSection} (creation slot + clock), attested reports use
 * {@link L1MetadataSections#attestedSetMetadataSection}, which carries nothing decided at dispatch.
 *
 * <p>Pure and stateless.
 */
@Slf4j
public final class ReportManifest {

    /** Version of the plain manifest. Published as "accounting_regime" up to 1.2, "standard" since 1.3. */
    public static final String VERSION = "1.3";

    /**
     * Version of the attested manifest (PROVISIONAL until the indexer ticket LOB-2457-INDEXER agrees it).
     * Differs from {@link #VERSION} only in the {@code metadata} header.
     */
    public static final String ATTESTED_VERSION = "2.0";

    /** Module name carried in an attested manifest's header and in the publishing set. */
    public static final String MODULE = "REPORT";

    private ReportManifest() {
    }

    /**
     * Report fields that go on-chain, as primitives so both tiers can call this with their own entity.
     *
     * @param reportData the stored report data tree. Leaves are either {@code {"v": value, "_o": order}}
     *                   maps (current format) or plain numbers (legacy). Values may be {@link BigDecimal}
     *                   (API tier, straight from the entity), or Integer/Long/Double/String (publisher,
     *                   after the JSON column round trip).
     */
    public record Fields(String reportTemplateType,
                         String intervalType,
                         short year,
                         String dataMode,
                         long reportVer,
                         short period,
                         @Nullable String reportStandard,
                         Map<String, Object> reportData) {
    }

    public static MetadataMap toMetadataMap(MetadataMap metadataHeader, MetadataMap orgSection, Fields fields) {
        MetadataMap globalMetadataMap = MetadataBuilder.createMap();
        globalMetadataMap.put("metadata", metadataHeader);
        globalMetadataMap.put("org", orgSection);
        globalMetadataMap.put("type", MODULE);
        globalMetadataMap.put("subType", fields.reportTemplateType());
        globalMetadataMap.put("interval", fields.intervalType());
        globalMetadataMap.put("year", String.valueOf(fields.year()));
        globalMetadataMap.put("mode", fields.dataMode());
        globalMetadataMap.put("ver", BigInteger.valueOf(fields.reportVer()));
        globalMetadataMap.put("period", BigInteger.valueOf(fields.period()));
        if (fields.reportStandard() != null) {
            // Omitted for legacy templates that predate this field, rather than publishing an empty/null value on-chain.
            // Published as "accounting_regime" up to metadata version 1.2; renamed to "standard" in 1.3.
            globalMetadataMap.put("standard", fields.reportStandard());
        }
        MetadataMap dataMap = MetadataBuilder.createMap();
        globalMetadataMap.put("data", createRecursiveMetadataSection(dataMap, fields.reportData()));

        return globalMetadataMap;
    }

    /**
     * Serialises reportData recursively. New format embeds fieldOrder with named keys:
     *   - Leaf field value is {"v": normalised_decimal, "_o": fieldOrder} — "v" = value, "_o" = order.
     *   - Section map contains "_o" for the section's own fieldOrder alongside its children.
     * Old format (plain numeric values / plain section maps) is also handled for backward compatibility.
     */
    private static MetadataMap createRecursiveMetadataSection(MetadataMap metadataMap, Map<String, Object> data) {
        data.forEach((key, value) -> {
            if ("_o".equals(key)) {
                metadataMap.put("_o", toBigInteger(value));
                return;
            }

            String snakeKey = toLowerSnakeCase(key);
            processDataValue(metadataMap, snakeKey, value);
        });

        return metadataMap;
    }

    private static void processDataValue(MetadataMap metadataMap, String snakeKey, Object value) {
        if (value == null) {
            log.debug("Null value for key: {}", snakeKey);
        } else if (value instanceof Map<?, ?> childMapRaw) {
            @SuppressWarnings("unchecked")
            Map<String, Object> childMap = (Map<String, Object>) childMapRaw;
            if (childMap.containsKey("v")) {
                processNewFormatLeaf(metadataMap, snakeKey, childMap);
            } else {
                processSection(metadataMap, snakeKey, childMap);
            }
        } else {
            processOldFormatLeaf(metadataMap, snakeKey, value);
        }
    }

    private static void processNewFormatLeaf(MetadataMap metadataMap, String snakeKey, Map<String, Object> childMap) {
        MetadataMap leafMap = MetadataBuilder.createMap();
        addLeafValue(leafMap, childMap.get("v"));
        if (childMap.containsKey("_o")) {
            leafMap.put("_o", toBigInteger(childMap.get("_o")));
        }
        metadataMap.put(snakeKey, leafMap);
    }

    private static void processSection(MetadataMap metadataMap, String snakeKey, Map<String, Object> childMap) {
        MetadataMap childMetadataMap = MetadataBuilder.createMap();
        createRecursiveMetadataSection(childMetadataMap, childMap);
        metadataMap.put(snakeKey, childMetadataMap);
    }

    private static void processOldFormatLeaf(MetadataMap metadataMap, String snakeKey, Object value) {
        String normalised = switch (value) {
            case Integer integerValue -> BigDecimals.normaliseString(BigDecimal.valueOf(integerValue));
            case Long longValue -> BigDecimals.normaliseString(BigDecimal.valueOf(longValue));
            case Double doubleValue -> BigDecimals.normaliseString(BigDecimal.valueOf(doubleValue));
            case BigDecimal bigDecimalValue -> BigDecimals.normaliseString(bigDecimalValue);
            default -> throw new IllegalArgumentException("Unsupported data type in report data: %s".formatted(value.getClass().getName()));
        };
        metadataMap.put(snakeKey, normalised);
    }

    private static void addLeafValue(MetadataMap leafMap, Object value) {
        if (value == null) {
            log.debug("Null leaf value, skipping");
        } else if (value instanceof Integer integerValue) {
            leafMap.put("v", BigDecimals.normaliseString(BigDecimal.valueOf(integerValue)));
        } else if (value instanceof Long longValue) {
            leafMap.put("v", BigDecimals.normaliseString(BigDecimal.valueOf(longValue)));
        } else if (value instanceof Double doubleValue) {
            leafMap.put("v", BigDecimals.normaliseString(BigDecimal.valueOf(doubleValue)));
        } else if (value instanceof BigDecimal bigDecimalValue) {
            leafMap.put("v", BigDecimals.normaliseString(bigDecimalValue));
        } else if (value instanceof String strValue) {
            leafMap.put("v", strValue);
        } else {
            throw new IllegalArgumentException("Unsupported leaf type in report data: %s".formatted(value.getClass().getName()));
        }
    }

    private static BigInteger toBigInteger(Object value) {
        if (value instanceof Integer i) return BigInteger.valueOf(i);
        if (value instanceof Long l) return BigInteger.valueOf(l);
        return BigInteger.ZERO;
    }

    private static @Nullable String toLowerSnakeCase(@Nullable String input) {
        if (input == null || input.isEmpty()) return input;

        return input
                .replaceAll("([a-z])([A-Z])", "$1_$2")
                .replaceAll("([A-Z])([A-Z][a-z])", "$1_$2")
                .replace(" ", "_")
                .toLowerCase();
    }
}
