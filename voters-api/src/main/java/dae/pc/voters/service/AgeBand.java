package dae.pc.voters.service;

/**
 * The age bands the aggregate statistics group ages by, in whole years on the asOf date. Citizens with no birth record
 * have no age, their band is null.
 */
public enum AgeBand {

    AGE_0_17("0-17", 0, 17),
    AGE_18_24("18-24", 18, 24),
    AGE_25_34("25-34", 25, 34),
    AGE_35_44("35-44", 35, 44),
    AGE_45_54("45-54", 45, 54),
    AGE_55_64("55-64", 55, 64),
    AGE_65_74("65-74", 65, 74),
    AGE_75_84("75-84", 75, 84),
    AGE_85_PLUS("85+", 85, null);

    private final String label;
    private final int min;
    private final Integer max;

    AgeBand(String label, int min, Integer max) {
        this.label = label;
        this.min = min;
        this.max = max;
    }

    /** The band's name in the results, e.g. 65-74. */
    public String label() {
        return label;
    }

    public int min() {
        return min;
    }

    /** The oldest age in the band, null for the last, which has no upper limit. */
    public Integer max() {
        return max;
    }
}
