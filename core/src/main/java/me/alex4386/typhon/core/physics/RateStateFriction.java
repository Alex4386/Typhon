package me.alex4386.typhon.core.physics;

/**
 * Rate- and state-dependent friction, in the regularised form Segall &amp; Anderson (2021, eq. 3) use for
 * the ring faults of a collapsing caldera (after Rice, Lapusta &amp; Ranjith 2001):
 * τ = a σ asinh[v / (2 v*) · exp((f0 + b ln(θ v* / dc)) / a)].
 *
 * <p>The state θ evolves by the aging law (Dieterich), dθ/dt = 1 − θ v / dc: the form of Segall &amp;
 * Anderson's integrated equations (their eq. 13c; their eq. 4 as printed is Ruina's slip law, which
 * has the same linear stability). Marone (1998, pp. 654-655) gives the laboratory reason for aging:
 * Beeler et al. (1994) found that friction heals during truly stationary contact.
 *
 * <p>The state is carried as ψ = ln θ (θ in seconds), which stays finite over the many decades θ
 * spans between a fast slip and a long hold. At steady state τ = σ (f0 + (a − b) ln(v / v*)): with
 * b &gt; a the fault weakens as it speeds up, which is what lets it stick and slip.
 *
 * <p>Allocation-free; the parameters are fixed per instance.
 */
public final class RateStateFriction {
    /**
     * The reference slip rate f0 belongs to (m/s): 1 µm/s, the reference laboratory friction is measured at
     * (Marone 1998, fig. 2). Flagged: Segall &amp; Anderson do not give theirs; another v* only shifts f0.
     */
    public static final double REFERENCE_MPS = 1e-6;

    /** Direct effect, evolution effect, friction at the reference rate. */
    public final double a, b, f0;
    /** State evolution distance (m). */
    public final double dcM;
    private final double lnRef;

    public RateStateFriction(double a, double b, double f0, double dcM) {
        if (!(a > 0) || !(b >= 0) || !(dcM > 0)) throw new IllegalArgumentException("friction a " + a + ", b " + b + ", dc " + dcM);
        this.a = a;
        this.b = b;
        this.f0 = f0;
        this.dcM = dcM;
        this.lnRef = Math.log(REFERENCE_MPS / dcM);
    }

    /** ln of v·exp((f0 + b ln(θ v* / dc))/a) / (2 v*) at v = 1: the log of the factor v multiplies inside the asinh. */
    private double lnFactor(double psi) {
        return (f0 + b * (psi + lnRef)) / a - Math.log(2 * REFERENCE_MPS);
    }

    /** Shear resistance (Pa) at an effective normal stress, a slip rate (m/s, may be negative) and a state ψ = ln θ. */
    public double tauPa(double sigmaPa, double vMPerS, double psi) {
        return a * sigmaPa * asinh(vMPerS, lnFactor(psi));
    }

    /** ∂τ/∂v (Pa·s/m). */
    public double dTauDv(double sigmaPa, double vMPerS, double psi) {
        double lf = lnFactor(psi);
        // a σ Φ / sqrt(1 + (vΦ)²), written so that it does not overflow when Φ is huge
        double x = Math.abs(vMPerS);
        if (x > 0 && Math.log(x) + lf > 20) return a * sigmaPa / x;
        double phi = Math.exp(lf);
        return a * sigmaPa * phi / Math.sqrt(1 + (vMPerS * phi) * (vMPerS * phi));
    }

    /** ∂τ/∂ψ (Pa). */
    public double dTauDpsi(double sigmaPa, double vMPerS, double psi) {
        double lf = lnFactor(psi), x = Math.abs(vMPerS);
        if (x == 0) return 0;
        double s = Math.log(x) + lf;
        // b σ · vΦ / sqrt(1 + (vΦ)²): the sign of v, and 1 once vΦ is large
        double share = s > 20 ? 1 : Math.exp(s) / Math.sqrt(1 + Math.exp(2 * s));
        return Math.signum(vMPerS) * b * sigmaPa * share;
    }

    /** The state at which the fault holds a shear stress while it slips at v (both of the same sign, v ≠ 0). */
    public double psiFor(double sigmaPa, double tauPa, double vMPerS) {
        // asinh(vΦ) = τ / (a σ): vΦ = sinh(τ / (a σ))
        double y = tauPa / (a * sigmaPa);
        double lnSinh = y > 20 ? y - Math.log(2) : Math.log(Math.sinh(y));
        double lf = lnSinh - Math.log(Math.abs(vMPerS));
        // lf = (f0 + b (ψ + lnRef)) / a − ln(2 v*)
        return ((lf + Math.log(2 * REFERENCE_MPS)) * a - f0) / b - lnRef;
    }

    /** The slip rate (m/s) at which the fault in state ψ holds a positive shear stress; 0 for none. */
    public double vFor(double sigmaPa, double tauPa, double psi) {
        if (!(tauPa > 0) || !(sigmaPa > 0)) return 0;
        double y = tauPa / (a * sigmaPa);
        double lnSinh = y > 20 ? y - Math.log(2) : Math.log(Math.sinh(y));
        return Math.exp(lnSinh - lnFactor(psi));
    }

    /** Steady-state friction coefficient at a slip rate: f0 + (a − b) ln(v / v*). */
    public double steadyFriction(double vMPerS) {
        return f0 + (a - b) * Math.log(vMPerS / REFERENCE_MPS);
    }

    /** Aging law in ψ: dψ/dt = e^(−ψ) − |v| / dc. */
    public double dPsiDt(double vMPerS, double psi) {
        return Math.exp(-psi) - Math.abs(vMPerS) / dcM;
    }

    /** asinh(v·e^lnFactor) without overflow. */
    private static double asinh(double v, double lnFactor) {
        if (v == 0) return 0;
        double x = Math.abs(v), s = Math.log(x) + lnFactor;
        double r;
        if (s > 20) r = s + Math.log(2); // asinh(y) = ln(2y) for large y
        else {
            double y = Math.exp(s);
            r = Math.log(y + Math.sqrt(y * y + 1));
        }
        return Math.signum(v) * r;
    }
}
