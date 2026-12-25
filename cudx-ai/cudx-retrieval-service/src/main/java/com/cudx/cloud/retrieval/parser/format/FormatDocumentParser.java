package com.cudx.cloud.retrieval.parser.format;

import com.cudx.cloud.retrieval.model.KbIngestionConfig;
import com.cudx.cloud.retrieval.model.ParsedDocument;

import java.io.IOException;
import java.util.Arrays;
import java.util.Objects;
import java.util.Set;

/**
 * 单一文档格式的结构化解析策略接口。
 * <p>
 * 由 {@link com.cudx.cloud.retrieval.parser.LocalStructuredDocumentParser} 按标准化文件扩展名自动路由分发，
 * 新增文档格式只需实现本接口并注册为 Spring Bean，无需修改门面调度逻辑。
 */
public interface FormatDocumentParser {

    /**
     * 格式解析上下文（统一封装单次解析入参，避免方法参数超限）。
     *
     * @param fileName        原始文件名
     * @param fileType        标准化小写文件扩展名
     * @param parserCode      归属顶层解析器编码
     * @param bytes           原始文件字节
     * @param ingestionConfig 知识库摄取配置
     */
    record FormatParseContext(
            String fileName,
            String fileType,
            String parserCode,
            byte[] bytes,
            KbIngestionConfig ingestionConfig
    ) {
        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof FormatParseContext other)) {
                return false;
            }
            return Objects.equals(fileName, other.fileName)
                    && Objects.equals(fileType, other.fileType)
                    && Objects.equals(parserCode, other.parserCode)
                    && Arrays.equals(bytes, other.bytes)
                    && Objects.equals(ingestionConfig, other.ingestionConfig);
        }

        @Override
        public int hashCode() {
            int result = Objects.hash(fileName, fileType, parserCode, ingestionConfig);
            return 31 * result + Arrays.hashCode(bytes);
        }

        @Override
        public String toString() {
            return "FormatParseContext[fileName=" + fileName
                    + ", fileType=" + fileType
                    + ", parserCode=" + parserCode
                    + ", bytesLength=" + (bytes != null ? bytes.length : 0)
                    + ", ingestionConfig=" + ingestionConfig + "]";
        }
    }

    /**
     * 返回当前解析器支持的小写文件扩展名集合（如 {@code pdf}、{@code docx}）；
     * 兜底纯文本解析器返回空集合。
     *
     * @return 支持的扩展名集合
     */
    Set<String> supportedFileTypes();

    /**
     * 将目标格式文档解析为统一的 {@link ParsedDocument} 结构化中间表示。
     *
     * @param context 格式解析上下文
     * @return 解析后的结构化文档对象
     * @throws IOException 文档读取或解析失败时抛出
     */
    ParsedDocument parse(FormatParseContext context) throws IOException;
}
