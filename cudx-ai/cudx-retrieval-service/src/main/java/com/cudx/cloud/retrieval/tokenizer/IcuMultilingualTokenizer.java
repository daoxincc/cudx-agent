package com.cudx.cloud.retrieval.tokenizer;

import com.cudx.cloud.retrieval.constant.RagConstants;
import com.cudx.cloud.retrieval.enums.RagPipelineStage;
import com.cudx.cloud.retrieval.model.RagCapabilityDescriptor;
import lombok.extern.slf4j.Slf4j;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.icu.ICUFoldingFilter;
import org.apache.lucene.analysis.icu.segmentation.ICUTokenizer;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 基于 Unicode UAX #29（Lucene ICU）的多语言混排分词与词法查询构造器。
 * <p>
 * 支持中文、英文、日文、韩文、泰文及欧洲多语种自动按字符脚本切分，
 * 同时执行 NFKC 字符规范化（全角转半角、大小写折叠、去除变音符号）与代码标识符驼峰/下划线子词补全，
 * 彻底解决传统空白分词对 CJK 语言失效及全词 AND 检索过严漏召的问题。
 */
@Slf4j
@Component
public class IcuMultilingualTokenizer implements TextTokenizer {

    /** 匹配驼峰或下划线技术标识符（如 UserContextHolder / chunk_size / ERR_5002） */
    private static final Pattern IDENTIFIER_PATTERN = Pattern.compile("[A-Za-z][A-Za-z0-9_\\-]{2,64}");
    /** 拆分驼峰命名中的子词边界 */
    private static final Pattern CAMEL_SPLIT_PATTERN = Pattern.compile("(?<=[a-z0-9])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])|[_\\-]");
    /** 安全过滤非 tsquery 合法词元字符（仅保留 Unicode 字母、数字与下划线） */
    private static final Pattern SAFE_TSQUERY_TOKEN = Pattern.compile("[^\\p{L}\\p{N}_]");

    /** 轻量多语言高频虚词停用词表（仅用于构造词法查询，避免虚词稀释 OR 召回权重） */
    private static final Set<String> QUERY_STOP_WORDS = Set.of(
            "的", "了", "在", "是", "我", "有", "和", "就", "不", "人", "都", "一", "一个", "上", "也",
            "很", "到", "说", "要", "去", "你", "会", "着", "没有", "看", "好", "自己", "这", "那",
            "吗", "呢", "啊", "吧", "请", "请问", "帮", "帮我", "什么", "怎么", "如何", "哪些", "哪个",
            "the", "a", "an", "is", "are", "was", "were", "be", "to", "of", "and", "in", "on", "for",
            "with", "as", "by", "at", "from", "that", "this", "it", "or", "what", "how", "why", "who"
    );

    @Override
    public String code() {
        return RagConstants.TOKENIZER_ICU_MULTILINGUAL;
    }

    @Override
    public List<String> tokenize(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        List<String> tokens = new ArrayList<>();
        try (ICUTokenizer tokenizer = new ICUTokenizer();
             TokenStream stream = new ICUFoldingFilter(tokenizer)) {
            tokenizer.setReader(new StringReader(text));
            CharTermAttribute termAttr = stream.addAttribute(CharTermAttribute.class);
            stream.reset();
            while (stream.incrementToken()) {
                String cleaned = sanitizeToken(termAttr.toString());
                if (!cleaned.isEmpty()) {
                    tokens.add(cleaned);
                }
            }
            stream.end();
        } catch (IOException ex) {
            log.warn("ICU 多语言分词异常，将回退基础空白切分: reason={}", ex.getMessage());
            for (String piece : text.toLowerCase(Locale.ROOT).split("\\s+")) {
                String cleaned = sanitizeToken(piece);
                if (!cleaned.isEmpty()) {
                    tokens.add(cleaned);
                }
            }
        }
        appendCodeIdentifierSubTokens(text, tokens);
        return tokens;
    }

    @Override
    public String toTsVectorInput(String text) {
        List<String> tokens = tokenize(text);
        if (tokens.isEmpty()) {
            return "";
        }
        return String.join(" ", tokens);
    }

    @Override
    public String toTsQueryExpression(String query) {
        List<String> rawTokens = tokenize(query);
        if (rawTokens.isEmpty()) {
            return "";
        }
        LinkedHashSet<String> selected = new LinkedHashSet<>();
        for (String token : rawTokens) {
            if (QUERY_STOP_WORDS.contains(token)) {
                continue;
            }
            selected.add(token);
            if (selected.size() >= RagConstants.MAX_LEXICAL_QUERY_TERMS) {
                break;
            }
        }
        // 若全部被停用词过滤（如极短虚词查询），则回退保留原词元防止空查询
        if (selected.isEmpty()) {
            for (String token : rawTokens) {
                selected.add(token);
                if (selected.size() >= RagConstants.MAX_LEXICAL_QUERY_TERMS) {
                    break;
                }
            }
        }
        return String.join(" | ", selected);
    }

    @Override
    public int estimateTokens(String text) {
        if (text == null || text.isBlank()) {
            return 0;
        }
        int cjkChars = 0;
        int otherChars = 0;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (Character.isWhitespace(ch)) {
                continue;
            }
            Character.UnicodeScript script = Character.UnicodeScript.of(ch);
            if (script == Character.UnicodeScript.HAN
                    || script == Character.UnicodeScript.HIRAGANA
                    || script == Character.UnicodeScript.KATAKANA
                    || script == Character.UnicodeScript.HANGUL) {
                cjkChars++;
            } else {
                otherChars++;
            }
        }
        return Math.max(1, (int) Math.ceil(cjkChars * 1.25 + otherChars / 3.8));
    }

    @Override
    public RagCapabilityDescriptor describe() {
        return new RagCapabilityDescriptor(
                RagPipelineStage.TOKENIZER.name(),
                code(),
                "多语言智能分词引擎",
                "支持中/英/日/韩及欧洲多语种混排分词、全半角规范化与代码标识符拆分",
                true,
                Map.of("multilingual", true, "codeIdentifierAware", true)
        );
    }

    /**
     * 补充提取文本中的驼峰/下划线技术标识符子词（如 {@code UserContextHolder} -> {@code user}, {@code context}, {@code holder}），
     * 使搜索全称或局部关键字均可命中。
     *
     * @param text   原始文本
     * @param tokens 已提取词元列表（原地追加）
     */
    private void appendCodeIdentifierSubTokens(String text, List<String> tokens) {
        Matcher matcher = IDENTIFIER_PATTERN.matcher(text);
        LinkedHashSet<String> extras = new LinkedHashSet<>();
        while (matcher.find()) {
            String raw = matcher.group();
            boolean hasCamelOrSep = raw.indexOf('_') >= 0 || raw.indexOf('-') >= 0 || containsMixedCase(raw);
            if (!hasCamelOrSep) {
                continue;
            }
            String fullNorm = sanitizeToken(raw.toLowerCase(Locale.ROOT));
            if (!fullNorm.isEmpty()) {
                extras.add(fullNorm);
            }
            for (String part : CAMEL_SPLIT_PATTERN.split(raw)) {
                String sub = sanitizeToken(part.toLowerCase(Locale.ROOT));
                if (sub.length() >= 2) {
                    extras.add(sub);
                }
            }
        }
        if (!extras.isEmpty()) {
            tokens.addAll(extras);
        }
    }

    /**
     * 判断标识符是否同时包含大写与小写字母。
     *
     * @param value 待判断字符串
     * @return 若同时存在大小写字母则返回 {@code true}
     */
    private boolean containsMixedCase(String value) {
        boolean hasUpper = false;
        boolean hasLower = false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isUpperCase(c)) {
                hasUpper = true;
            } else if (Character.isLowerCase(c)) {
                hasLower = true;
            }
            if (hasUpper && hasLower) {
                return true;
            }
        }
        return false;
    }

    /**
     * 清洗词元中不适合写入 tsquery 的特殊符号。
     *
     * @param raw 原始词元
     * @return 清洗后的安全词元
     */
    private String sanitizeToken(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        return SAFE_TSQUERY_TOKEN.matcher(raw.trim()).replaceAll("");
    }
}
