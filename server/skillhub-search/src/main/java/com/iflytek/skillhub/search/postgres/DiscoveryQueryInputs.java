package com.iflytek.skillhub.search.postgres;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

final class DiscoveryQueryInputs {
    private static final Pattern CHOICE = Pattern.compile("(?i:\\s+or\\s+)|或者|或是|抑或|或(?!许|者|然|多或少)");
    private static final Pattern CLAUSE_BOUNDARY = Pattern.compile("[，,。.!！?？;；:\\n：]");
    private static final int MAX_INPUTS = 4;

    private DiscoveryQueryInputs() {}

    static List<String> forTask(String task) {
        if (!CHOICE.matcher(task).find()) return List.of(task);
        var inputs = new ArrayList<String>(MAX_INPUTS);
        inputs.add(task);
        for (String clause : CLAUSE_BOUNDARY.split(task)) {
            String[] options = CHOICE.split(clause, -1);
            if (options.length < 2 || options.length > MAX_INPUTS - inputs.size()) continue;
            var alternatives = new ArrayList<String>(options.length);
            for (String option : options) {
                String text = option.strip();
                if (text.codePointCount(0, text.length()) < 3) break;
                alternatives.add(text);
            }
            if (alternatives.size() == options.length) inputs.addAll(alternatives);
        }
        return inputs;
    }
}
