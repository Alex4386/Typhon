package me.alex4386.typhon.core.job;

import java.util.Objects;
import java.util.function.Function;

/** A job, then the job made of its result ({@link ResumableJob#then}). */
final class Chain<A, R> implements ResumableJob<R> {
    private final ResumableJob<A> first;
    private final Function<? super A, ? extends ResumableJob<R>> next;
    private ResumableJob<R> second;

    Chain(ResumableJob<A> first, Function<? super A, ? extends ResumableJob<R>> next) {
        this.first = Objects.requireNonNull(first);
        this.next = Objects.requireNonNull(next);
    }

    @Override
    public boolean step(StepBudget budget) {
        if (second == null) {
            if (!first.ready() || !first.step(budget)) return false;
            second = Objects.requireNonNull(next.apply(first.result()), "then() made no job");
            if (budget.spent() || !second.ready()) return false;
        }
        return second.step(budget);
    }

    @Override
    public R result() {
        if (second == null) throw new IllegalStateException("not done");
        return second.result();
    }

    @Override
    public boolean ready() {
        return second == null ? first.ready() : second.ready();
    }

    @Override
    public Priority priority() {
        return first.priority();
    }

    @Override
    public Place place() {
        return first.place();
    }

    @Override
    public String name() {
        return first.name();
    }

    @Override
    public void cancel() {
        if (second == null) first.cancel();
        else second.cancel();
    }
}
