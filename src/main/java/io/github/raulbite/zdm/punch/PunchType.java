package io.github.raulbite.zdm.punch;

public enum PunchType {
    IN("I"), OUT("O");

    private final String legacyCode;

    PunchType(String legacyCode) { this.legacyCode = legacyCode; }

    public String legacyCode() { return legacyCode; }

    public static PunchType fromLegacy(String code) {
        return switch (code.trim()) {
            case "I" -> IN;
            case "O" -> OUT;
            default -> throw new IllegalArgumentException("unknown legacy punch type " + code);
        };
    }
}
