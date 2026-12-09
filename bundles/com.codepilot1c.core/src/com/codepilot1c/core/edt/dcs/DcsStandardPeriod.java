package com.codepilot1c.core.edt.dcs;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.Set;

import com._1c.g5.v8.dt.mcore.StandardPeriodVariant;
import com._1c.g5.v8.dt.mcore.util.Date;
import com.google.gson.annotations.SerializedName;
import com.codepilot1c.core.edt.metadata.MetadataOperationCode;
import com.codepilot1c.core.edt.metadata.MetadataOperationException;

/** Typed default value of a data composition parameter. */
public record DcsStandardPeriod(String variant, @SerializedName("start_date") String startDate,
        @SerializedName("end_date") String endDate) {

    private static final DateTimeFormatter FORMAT = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss");
    private static final LocalDateTime EMPTY_DATE = LocalDateTime.of(1, 1, 1, 0, 0);
    private static final Set<String> KEYS = Set.of("variant", "start_date", "end_date");

    public static DcsStandardPeriod parse(Object patch) {
        if (patch == null) {
            return null;
        }
        if (!(patch instanceof Map<?, ?> input) || !KEYS.containsAll(input.keySet())
                || !(input.get("variant") instanceof String variant) || StandardPeriodVariant.get(variant) == null) {
            throw invalid("standard_period requires a valid EDT variant literal");
        }
        if (input.containsKey("start_date") != input.containsKey("end_date")
                || "Custom".equals(variant) && !input.containsKey("start_date")) {
            throw invalid("standard_period requires both start_date and end_date for an explicit interval");
        }
        LocalDateTime start = input.containsKey("start_date") ? parseDate(input.get("start_date")) : EMPTY_DATE;
        LocalDateTime end = input.containsKey("end_date") ? parseDate(input.get("end_date")) : EMPTY_DATE;
        if (start.isAfter(end)) {
            throw invalid("standard_period start_date must precede or equal end_date");
        }
        return new DcsStandardPeriod(variant, FORMAT.format(start), FORMAT.format(end));
    }

    public Map<String, String> payload() {
        return Map.of("variant", variant, "start_date", startDate, "end_date", endDate);
    }

    static String formatDate(Date value) {
        return FORMAT.format(value == null ? EMPTY_DATE : LocalDateTime.of(value.getYear(), value.getMonth(),
                value.getDay(), value.getHour(), value.getMinute(), value.getSecond()));
    }

    static Date toEdtDate(String text) {
        LocalDateTime value = parseDate(text);
        return new Date(value.getYear(), value.getMonthValue(), value.getDayOfMonth(),
                value.getHour(), value.getMinute(), value.getSecond());
    }

    private static LocalDateTime parseDate(Object input) {
        if (input instanceof String text) {
            try {
                LocalDateTime value = LocalDateTime.parse(text);
                if (value.getYear() >= 1 && value.getYear() <= 9999 && value.getNano() == 0) {
                    return value;
                }
            } catch (DateTimeParseException e) {
                throw invalid("standard_period dates must be ISO local date-times with second precision");
            }
        }
        throw invalid("standard_period dates must be ISO local date-times with second precision");
    }

    private static MetadataOperationException invalid(String message) {
        return new MetadataOperationException(MetadataOperationCode.INVALID_PROPERTY_VALUE, message, false);
    }
}
