package moe.pentyum.evernight.agent.astro;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/** An observation round and the one-based ordinal in that exposure. */
record CatalogNumber(int round, int ordinal) {
    CatalogNumber {
        if (round < 1 || ordinal < 1) throw new IllegalArgumentException("星表编号必须为正整数");
    }

    static CatalogNumber parse(String value) {
        int dot = value.indexOf('.');
        if (dot < 0) throw new IllegalArgumentException("请使用完整星表编号 X.Y");
        int round = Integer.parseInt(value.substring(0, dot));
        int ordinal = Integer.parseInt(value.substring(dot + 1));
        if (round < 1 || !value.equals(round + "." + ordinal))
            throw new IllegalArgumentException("请使用星表中的完整编号 X.Y");
        return new CatalogNumber(round, ordinal);
    }

    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    static CatalogNumber fromJson(Object value) {
        if (value instanceof String id && id.contains(".")) return parse(id);
        throw new IllegalArgumentException("星表编号 X.Y 必须使用 JSON 字符串");
    }

    @JsonValue String wireValue() {
        return round + "." + ordinal;
    }
}
