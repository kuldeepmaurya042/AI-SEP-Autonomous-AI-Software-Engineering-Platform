package com.aisep.orchestration.domain;

import com.aisep.access.api.Capability;
import com.aisep.project.api.Stage;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Validates a proposed plan against the project and the requester (SDD 7.2 step 2, FR-ORC-001,
 * -002, BR-06). Every rule is deterministic: the model proposes, this decides.
 *
 * <ul>
 *   <li>each task has one stage, and its capability is the stage's capability;
 *   <li>the stage is in the target scope and not already complete;
 *   <li>the requester holds the capability now (FR-ORC-002, D-08);
 *   <li>dependencies exist, point to the same or an earlier stage, and form no cycle;
 *   <li>requirement keys belong to the approved baseline;
 *   <li>every target-scope stage the requester can perform and that is not complete has a task.
 * </ul>
 */
public final class PlanValidator {

    public static final int MAX_TASKS = 100;
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9._-]{1,30}");

    /** A validated task with its stage resolved; keys stay as proposed (the engine assigns stored keys). */
    public record ValidTask(ProposedTask proposed, Stage stage) {}

    public record Result(List<ValidTask> tasks, List<String> errors) {
        public boolean valid() {
            return errors.isEmpty();
        }
    }

    private PlanValidator() {}

    public static Result validate(List<ProposedTask> tasks, Set<Stage> targetScope, Set<Capability> requesterCapabilities,
            Set<String> baselineKeys, Set<Stage> completedStages) {
        List<String> errors = new ArrayList<>();
        Map<String, ValidTask> byKey = new LinkedHashMap<>();
        if (tasks == null || tasks.isEmpty()) {
            return new Result(List.of(), List.of("The plan has no tasks."));
        }
        if (tasks.size() > MAX_TASKS) {
            return new Result(List.of(), List.of("A plan has at most " + MAX_TASKS + " tasks."));
        }
        for (ProposedTask t : tasks) {
            String key = t.key() == null ? "" : t.key().strip();
            if (!KEY.matcher(key).matches()) {
                errors.add("Task key \"" + key + "\" must be 1 to 30 letters, digits, dots, dashes or underscores.");
                continue;
            }
            if (byKey.containsKey(key)) {
                errors.add("Task key " + key + " is used twice.");
                continue;
            }
            if (t.title() == null || t.title().isBlank() || t.title().length() > 300) {
                errors.add(key + ": give a title of up to 300 characters.");
            }
            if (t.description() == null || t.description().isBlank() || t.description().length() > 20_000) {
                errors.add(key + ": describe the task in 1 to 20,000 characters.");
            }
            Stage stage;
            try {
                stage = Stage.valueOf(t.stage() == null ? "" : t.stage().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                errors.add(key + ": \"" + t.stage() + "\" is not a stage (ARCHITECTURE, DEVELOPMENT, TESTING, SECURITY_REVIEW, DOCUMENTATION).");
                continue;
            }
            if (t.capability() != null && !t.capability().isBlank()
                    && !t.capability().equalsIgnoreCase(stage.capability().name())) {
                errors.add(key + ": the " + stage + " stage is done by " + stage.capability() + ", not " + t.capability() + ".");
            }
            if (!targetScope.contains(stage)) {
                errors.add(key + ": " + stage + " is outside the project's target scope.");
            } else if (completedStages.contains(stage)) {
                errors.add(key + ": " + stage + " is already complete.");
            }
            if (!requesterCapabilities.contains(stage.capability())) {
                errors.add(key + ": you do not hold the " + stage.capability() + " capability needed for " + stage + ".");
            }
            for (String r : t.requirementKeys() == null ? List.<String>of() : t.requirementKeys()) {
                if (!baselineKeys.contains(r)) {
                    errors.add(key + ": " + r + " is not a requirement of the approved baseline.");
                }
            }
            byKey.put(key, new ValidTask(t, stage));
        }
        for (ValidTask v : byKey.values()) {
            for (String d : v.proposed().dependsOn() == null ? List.<String>of() : v.proposed().dependsOn()) {
                ValidTask dep = byKey.get(d);
                if (dep == null) {
                    errors.add(v.proposed().key() + " depends on " + d + ", which is not in the plan.");
                } else if (dep.stage().ordinal() > v.stage().ordinal()) {
                    errors.add(v.proposed().key() + " (" + v.stage() + ") cannot depend on " + d + " of the later stage " + dep.stage() + ".");
                } else if (d.equals(v.proposed().key())) {
                    errors.add(v.proposed().key() + " depends on itself.");
                }
            }
        }
        String cycle = findCycle(byKey);
        if (cycle != null) {
            errors.add("The dependencies form a cycle: " + cycle + ".");
        }
        Set<Stage> covered = new HashSet<>();
        byKey.values().forEach(v -> covered.add(v.stage()));
        for (Stage s : Stage.values()) {
            if (targetScope.contains(s) && !completedStages.contains(s) && requesterCapabilities.contains(s.capability())
                    && !covered.contains(s)) {
                errors.add("The plan has no task for " + s + ", which is in the target scope.");
            }
        }
        return new Result(errors.isEmpty() ? List.copyOf(byKey.values()) : List.of(), errors);
    }

    private static String findCycle(Map<String, ValidTask> tasks) {
        Map<String, Integer> state = new HashMap<>();
        for (String start : tasks.keySet()) {
            Deque<String> path = new ArrayDeque<>();
            String c = dfs(start, tasks, state, path);
            if (c != null) {
                return c;
            }
        }
        return null;
    }

    private static String dfs(String k, Map<String, ValidTask> tasks, Map<String, Integer> state, Deque<String> path) {
        Integer s = state.get(k);
        if (s != null && s == 2) {
            return null;
        }
        if (s != null && s == 1) {
            List<String> cyc = new ArrayList<>();
            boolean on = false;
            for (String p : (Iterable<String>) path::descendingIterator) {
                if (p.equals(k)) {
                    on = true;
                }
                if (on) {
                    cyc.add(p);
                }
            }
            cyc.add(k);
            return String.join(" → ", cyc);
        }
        state.put(k, 1);
        path.push(k);
        ValidTask t = tasks.get(k);
        if (t != null) {
            for (String d : t.proposed().dependsOn() == null ? List.<String>of() : t.proposed().dependsOn()) {
                if (tasks.containsKey(d) && !d.equals(k)) {
                    String c = dfs(d, tasks, state, path);
                    if (c != null) {
                        return c;
                    }
                }
            }
        }
        path.pop();
        state.put(k, 2);
        return null;
    }
}
