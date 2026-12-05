package shipwrights.genesis.compat.vs;

final class MutationBudget {
    private final int allowance;
    private long tick = Long.MIN_VALUE, balance;
    MutationBudget(int allowance) {
        this.allowance = allowance;
    }
    void begin(long now) {
        if (now != tick) {
            balance = Math.min(allowance, balance + allowance);
            tick = now;
        }
    }
    boolean ordinary() {
        return balance > 0;
    }
    void charge(int members) {
        if (members < 0) throw new IllegalArgumentException();
        balance -= members;
    }
    long debt() {
        return Math.max(0, -balance);
    }
}
