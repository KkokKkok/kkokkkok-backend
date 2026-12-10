package com.kkokkkok.backend.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.ToDoubleFunction;

/**
 * Which photos to protect first ("꼭 보호 편집이 필요한 사진"): the few photos whose editing lowers
 * the cumulative score most, and each one's part of that drop. The cumulative score service does the
 * same for its own score (kkokkkok-multi-research-poc lib/priority.mjs); the two are kept alike.
 * <ol>
 * <li>Candidates: a photo is worth max(its own drop, its group's drop / the group's photos), so a
 *     place that takes two photos to hide is not passed over because neither photo lowers the score
 *     alone. The {@link #MAX_CANDIDATES} most worth, in the order given when equal.</li>
 * <li>Every set of up to {@link #MAX_PICKS} candidates is tried: the largest drop, the fewest photos
 *     when equal.</li>
 * <li>The drop is shared between the chosen photos by their Shapley values (a photo's average gain
 *     over every order the photos could be edited in), then handed out in whole points that add up
 *     to the drop of the rounded score.</li>
 * </ol>
 */
final class CumulativePriority {
    static final int MAX_PICKS = 3;
    static final int MAX_CANDIDATES = 10;
    private static final double EPSILON = 1e-9;

    private CumulativePriority() {}

    /** {@code reduction}: whole points of the drop; {@code share}: the Shapley value before rounding. */
    record Pick(UUID id, int reduction, double share) {}

    /** The rounded score before and after the picks are edited; no picks when nothing lowers it. */
    record Result(int before, int after, List<Pick> picks) {}

    /**
     * @param groups per group, the photos an edit can change, in order
     * @param exactWithout the score before rounding once the given photos are edited
     */
    static Result choose(List<List<UUID>> groups, ToDoubleFunction<Set<UUID>> exactWithout) {
        double base = exactWithout.applyAsDouble(Set.of());
        Map<Set<UUID>, Double> memo = new HashMap<>();
        ToDoubleFunction<List<UUID>> drop = ids -> memo.computeIfAbsent(new TreeSet<>(ids),
                key -> base - exactWithout.applyAsDouble(key));

        record Worth(UUID id, double value) {}
        List<Worth> worth = new ArrayList<>();
        for (List<UUID> ids : groups) {
            double whole = ids.isEmpty() ? 0 : drop.applyAsDouble(ids) / ids.size();
            for (UUID id : ids) {
                double value = Math.max(drop.applyAsDouble(List.of(id)), whole);
                if (value > EPSILON) worth.add(new Worth(id, value));
            }
        }
        // A stable sort: the order given when equal.
        List<UUID> candidates = worth.stream().sorted(Comparator.comparingDouble(Worth::value).reversed())
                .limit(MAX_CANDIDATES).map(Worth::id).toList();

        // Smaller sets first, so that a larger one has to lower the score further to be chosen.
        List<UUID> best = List.of();
        double bestDrop = 0;
        for (int size = 1; size <= MAX_PICKS; size++) {
            for (List<UUID> chosen : sets(candidates, size)) {
                double value = drop.applyAsDouble(chosen);
                if (value > bestDrop + EPSILON) { best = chosen; bestDrop = value; }
            }
        }
        int before = (int) Math.round(base), after = (int) Math.round(base - bestDrop);
        if (best.isEmpty()) return new Result(before, before, List.of());

        double[] shares = shapley(best, drop);
        int[] points = apportion(shares, before - after);
        List<Pick> picks = new ArrayList<>();
        for (int index = 0; index < best.size(); index++)
            picks.add(new Pick(best.get(index), points[index], Math.round(shares[index] * 100.0) / 100.0));
        picks.sort(Comparator.comparingDouble(Pick::share).reversed());
        return new Result(before, after, List.copyOf(picks));
    }

    /**
     * The result as a cumulative run gives it ({@code protectionPriority}): each photo with its part of
     * the drop and, from its group's {@code evidence}, its riskiest cue, cue count and level.
     * @param groups the run's groups as returned ({@code groupId}, {@code assetIds}, {@code evidence})
     */
    static Map<String, Object> view(Integer score, Result result, List<Map<String, Object>> groups) {
        Map<String, Object> view = new LinkedHashMap<>();
        boolean chosen = score != null && result != null && !result.picks().isEmpty();
        view.put("scoreBefore", score);
        view.put("scoreAfter", chosen ? (Integer) result.after() : score);
        List<Map<String, Object>> photos = new ArrayList<>();
        if (chosen) for (Pick pick : result.picks()) {
            Map<String, Object> photo = new LinkedHashMap<>();
            photo.put("assetId", pick.id());
            photo.put("scoreReduction", pick.reduction());
            // Before rounding: a score near 100 moves by less than a point per photo.
            photo.put("scoreReductionExact", pick.share());
            for (Map<String, Object> group : groups) {
                if (!(group.get("assetIds") instanceof List<?> assetIds) || !assetIds.contains(pick.id())) continue;
                photo.put("groupId", group.get("groupId"));
                String title = null;
                double strongest = 0;
                int count = 0;
                if (group.get("evidence") instanceof List<?> evidence) for (Object item : evidence) {
                    if (!(item instanceof Map<?, ?> cue) || !pick.id().equals(cue.get("assetId"))) continue;
                    count++;
                    double specificity = cue.get("specificity") instanceof Number number ? number.doubleValue() : 0;
                    // Named as the photo's own result names it (the card wording), else by the kind of cue.
                    if (title == null || specificity > strongest) {
                        title = cue.get("display") instanceof Map<?, ?> display && display.get("title") instanceof String label && !label.isBlank()
                                ? label : String.valueOf(cue.get("title"));
                        strongest = specificity;
                    }
                    if (photo.get("inspectionId") == null && cue.get("inspectionId") != null) photo.put("inspectionId", cue.get("inspectionId"));
                }
                photo.put("topCueTitle", title);
                photo.put("cueCount", count);
                photo.put("riskLevel", riskLevel(strongest));
            }
            photos.add(photo);
        }
        view.put("photos", photos);
        return view;
    }

    /** A cue strength as the level a single-photo result shows: 1.0 high, 0.6 caution, 0.2 low. */
    static String riskLevel(double specificity) {
        return specificity >= 1.0 ? "high" : specificity >= 0.6 ? "caution" : specificity > 0 ? "low" : "not_assessed";
    }

    private static List<List<UUID>> sets(List<UUID> from, int size) {
        List<List<UUID>> out = new ArrayList<>();
        collect(from, size, 0, new ArrayList<>(), out);
        return out;
    }

    private static void collect(List<UUID> from, int size, int start, List<UUID> chosen, List<List<UUID>> out) {
        if (chosen.size() == size) { out.add(List.copyOf(chosen)); return; }
        for (int index = start; index < from.size(); index++) {
            chosen.add(from.get(index));
            collect(from, size, index + 1, chosen, out);
            chosen.remove(chosen.size() - 1);
        }
    }

    /** The average, over every order of {@code ids}, of what each adds to the drop when it joins those before it. */
    private static double[] shapley(List<UUID> ids, ToDoubleFunction<List<UUID>> drop) {
        double[] shares = new double[ids.size()];
        int[] orders = {0};
        walk(ids, drop, new ArrayList<>(), shares, orders);
        for (int index = 0; index < shares.length; index++) shares[index] /= orders[0];
        return shares;
    }

    private static void walk(List<UUID> ids, ToDoubleFunction<List<UUID>> drop, List<UUID> done, double[] shares, int[] orders) {
        if (done.size() == ids.size()) { orders[0]++; return; }
        double so = done.isEmpty() ? 0 : drop.applyAsDouble(done);
        for (int index = 0; index < ids.size(); index++) {
            UUID id = ids.get(index);
            if (done.contains(id)) continue;
            done.add(id);
            int ordersBefore = orders[0];
            double gain = drop.applyAsDouble(done) - so;
            walk(ids, drop, done, shares, orders);
            shares[index] += gain * (orders[0] - ordersBefore);
            done.remove(done.size() - 1);
        }
    }

    /** {@code total} whole points in proportion to {@code shares} (largest remainder; the earlier one when equal). */
    static int[] apportion(double[] shares, int total) {
        int[] points = new int[shares.length];
        double sum = 0;
        for (double share : shares) sum += share;
        if (total <= 0 || sum <= EPSILON) return points;
        double[] rest = new double[shares.length];
        int left = total;
        for (int index = 0; index < shares.length; index++) {
            double quota = shares[index] * total / sum;
            points[index] = (int) Math.floor(quota);
            rest[index] = quota - points[index];
            left -= points[index];
        }
        List<Integer> order = new ArrayList<>();
        for (int index = 0; index < shares.length; index++) order.add(index);
        order.sort(Comparator.comparingDouble((Integer index) -> rest[index]).reversed());
        for (int index : order) { if (left <= 0) break; points[index]++; left--; }
        return points;
    }
}
