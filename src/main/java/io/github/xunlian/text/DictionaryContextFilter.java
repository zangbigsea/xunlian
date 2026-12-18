package io.github.xunlian.text;

import com.hankcs.hanlp.dictionary.CoreDictionary;
import com.hankcs.hanlp.seg.Dijkstra.DijkstraSegment;
import com.hankcs.hanlp.seg.Segment;
import com.hankcs.hanlp.seg.common.Term;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 结合本地词典、命中两端边界和替换差异复核词库候选，覆盖补字、删字及换字。
 * 不维护问题词豁免清单，无法取得可靠词典证据时保留原命中。
 *
 * @author zanghaibin
 */
final class DictionaryContextFilter {
    static final int VERSION = 4;
    private static final ThreadLocal<Segment> SEGMENT = ThreadLocal.withInitial(
            () -> new DijkstraSegment().enableCustomDictionary(false).enableOffset(true));
    private static final Pattern ENTITY = Pattern.compile(
            "[\\p{IsHan}A-Za-z0-9·（）()]{4,60}(?:有限公司|合作社|家庭农场|农场|研究院|研究所|事务所)"
                    + "(?:[（(][\\p{IsHan}、]{2,15}[）)])?");
    private final String text;
    private List<Term> terms;
    private boolean[] knownInterior;

    DictionaryContextFilter(String text) { this.text = text; }

    boolean suppresses(int index, String word, String replacement) {
        return suppresses(index, word, replacement, false);
    }

    boolean suppresses(int index, String word, String replacement, boolean spelling) {
        if (word.length() < 2 || replacement.isEmpty() || word.equals(replacement)) return false;
        int prefix = commonPrefix(word, replacement);
        int suffix = commonSuffix(word, replacement, prefix);
        // 完全无共同文字的任意替换不能用词边界擅自豁免。
        if (prefix + suffix == 0 && !spelling) return false;
        // 独立展示的完整机构名称只保护扩写建议，换字、删字仍接受词典边界复核。
        if (isInsertion(word, replacement, prefix, suffix) && word.length() >= 3
                && ENTITY.matcher(text.strip()).matches()) return true;
        ensureTerms();
        int end = index + word.length();
        return knownInterior[index] || knownInterior[end];
    }

    /** 补引号和由完整实词构成的一般扩写只能作表述建议，不能直接视为严重错字。 */
    boolean advisory(String word, String replacement) {
        if (!word.equals(replacement) && withoutQuotes(word).equals(withoutQuotes(replacement))) return true;
        int prefix = commonPrefix(word, replacement), suffix = commonSuffix(word, replacement, prefix);
        if (!isInsertion(word, replacement, prefix, suffix)) return false;
        List<Term> words = SEGMENT.get().seg(word);
        if (words.size() < 2) return false;
        for (Term term : words) {
            if (term.word.length() < 2 || !known(term) || term.nature.toString().startsWith("nr")
                    || term.nature.toString().startsWith("nt")) return false;
        }
        return true;
    }

    private void ensureTerms() {
        if (terms != null) return;
        terms = SEGMENT.get().seg(text);
        knownInterior = new boolean[text.length() + 1];
        for (Term term : terms) {
            if (term.word.length() < 2 || !known(term) || !text.startsWith(term.word, term.offset)) continue;
            for (int i = term.offset + 1; i < term.offset + term.word.length(); i++) knownInterior[i] = true;
        }
    }

    private static boolean known(Term term) {
        if (term.nature == null || CoreDictionary.getTermFrequency(term.word) <= 0) return false;
        String nature = term.nature.toString();
        return nature.startsWith("n") || nature.startsWith("v") || nature.startsWith("a") || nature.equals("j");
    }

    private static int commonPrefix(String word, String replacement) {
        int i = 0;
        while (i < Math.min(word.length(), replacement.length()) && word.charAt(i) == replacement.charAt(i)) i++;
        return i;
    }

    private static int commonSuffix(String word, String replacement, int prefix) {
        int i = 0;
        while (i < Math.min(word.length(), replacement.length()) - prefix
                && word.charAt(word.length() - 1 - i) == replacement.charAt(replacement.length() - 1 - i)) i++;
        return i;
    }

    private static boolean isInsertion(String word, String replacement, int prefix, int suffix) {
        return replacement.length() > word.length() && prefix + suffix == word.length();
    }

    private static String withoutQuotes(String value) { return value.replaceAll("[“”‘’\\\"']", ""); }
}
