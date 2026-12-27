package com.cudx.cloud.retrieval.parser;

import com.cudx.cloud.retrieval.enums.ParseMode;
import com.cudx.cloud.retrieval.model.KbIngestionConfig;
import com.cudx.cloud.retrieval.model.ParsedDocument;
import com.cudx.cloud.retrieval.model.RagCapabilityDescriptor;

import java.io.IOException;
import java.util.Arrays;
import java.util.Objects;

/**
 * 文档解析器 SPI 扩展接口。
 * <p>
 * 负责将任意原始文件字节流解析为统一的 {@link ParsedDocument} 结构化中间表示（Document IR）。
 * 未来接入外部高精度版面解析引擎（如 Unstructured / Docling / MinerU）时，只需新增实现类并注册为 Spring Bean，
 * 无需修改上游摄取管线或下游切片逻辑。
 */
public interface DocumentParser {

    /**
     * 文档解析输入封装对象。
     *
     * @param fileName        原始文件名
     * @param fileType        标准化文件扩展名（小写）
     * @param bytes           文件字节内容
     * @param ingestionConfig 知识库摄取配置
     * @param tenantId        租户标识（用于多模态/外部解析器按租户解析模型配置，可为空）
     */
    record ParseInput(
            String fileName,
            String fileType,
            byte[] bytes,
            KbIngestionConfig ingestionConfig,
            String tenantId
    ) {
        /**
         * 兼容历史四参构造器（不携带租户上下文）。
         */
        public ParseInput(String fileName, String fileType, byte[] bytes, KbIngestionConfig ingestionConfig) {
            this(fileName, fileType, bytes, ingestionConfig, null);
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof ParseInput other)) {
                return false;
            }
            return Objects.equals(fileName, other.fileName)
                    && Objects.equals(fileType, other.fileType)
                    && Arrays.equals(bytes, other.bytes)
                    && Objects.equals(ingestionConfig, other.ingestionConfig)
                    && Objects.equals(tenantId, other.tenantId);
        }

        @Override
        public int hashCode() {
            int result = Objects.hash(fileName, fileType, ingestionConfig, tenantId);
            return 31 * result + Arrays.hashCode(bytes);
        }

        @Override
        public String toString() {
            return "ParseInput[fileName=" + fileName
                    + ", fileType=" + fileType
                    + ", bytesLength=" + (bytes != null ? bytes.length : 0)
                    + ", tenantId=" + tenantId
                    + ", ingestionConfig=" + ingestionConfig + "]";
        }
    }

    /**
     * 返回解析器唯一编码。
     *
     * @return 解析器编码
     */
    String code();

    /**
     * 返回解析器匹配优先级（数值越小优先级越高，外部高精度解析器可设置更小值以在 HIGH_PRECISION 模式下优先匹配）。
     *
     * @return 优先级序号
     */
    default int order() {
        return 100;
    }

    /**
     * 判断当前解析器在指定解析模式下是否支持处理目标文件类型。
     *
     * @param fileType 标准化文件扩展名（小写）
     * @param mode     期望的解析模式
     * @return 若支持则返回 {@code true}
     */
    boolean supports(String fileType, ParseMode mode);

    /**
     * 将原始文件解析为统一的 {@link ParsedDocument} 结构化中间表示。
     *
     * @param input 解析输入
     * @return 结构化解析结果
     * @throws IOException 读取或解析文件失败时抛出
     */
    ParsedDocument parse(ParseInput input) throws IOException;

    /**
     * 返回当前解析器的能力自描述信息。
     *
     * @return 能力自描述对象
     */
    RagCapabilityDescriptor describe();
}
