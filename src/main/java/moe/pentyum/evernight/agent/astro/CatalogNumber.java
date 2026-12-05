package moe.pentyum.evernight.agent.astro;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/** Round zero is reserved for integer identifiers in historical captures. */
record CatalogNumber(int round, int ordinal) {
    CatalogNumber {
        if (round < 0 || ordinal < 1) throw new IllegalArgumentException("星表编号必须为正整数");
    }

    static CatalogNumber parse(String value) {
        int dot = value.indexOf('.');
        if (dot < 0) return new CatalogNumber(0, Integer.parseInt(value));
        int round = Integer.parseInt(value.substring(0, dot));
        int ordinal = Integer.parseInt(value.substring(dot + 1));
        if (round < 1 || !value.equals(round + "." + ordinal))
            throw new IllegalArgumentException("请使用星表中的完整编号 X.Y");
        return new CatalogNumber(round, ordinal);
    }

    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    static CatalogNumber fromJson(Object value) {
        if (value instanceof Integer ordinal) return new CatalogNumber(0, ordinal);
        if (value instanceof String id && id.contains(".")) return parse(id);
        throw new IllegalArgumentException("星表编号 X.Y 必须使用 JSON 字符串");
    }

    @JsonValue Object wireValue() {
        return round == 0 ? ordinal : round + "." + ordinal;
    }
}
