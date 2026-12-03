package edu.project2.rag;

import edu.project2.rag.model.DashScopeGateway;
import edu.project2.rag.model.DemoGateway;
import edu.project2.rag.model.ModelGateway;
import java.util.Set;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
@EnableConfigurationProperties(RagApplication.Settings.class)
public class RagApplication {
    public static void main(String[] args) {
        SpringApplication.run(RagApplication.class, args);
    }

    @Bean
    ModelGateway modelGateway(Settings settings) {
        return switch (settings.mode()) {
            case "demo" -> new DemoGateway();
            case "live" -> {
                if (settings.apiKey().isBlank()) {
                    throw new IllegalStateException("请在服务端配置 DASHSCOPE_API_KEY，或用 RAG_MODE=demo 启动本地演示。");
                }
                for (String model : new String[]{settings.chatModel(), settings.embeddingModel(), settings.rerankModel()}) {
                    if (model.isBlank()) {
                        throw new IllegalStateException("请配置完整的百炼模型 ID。");
                    }
                }
                yield new DashScopeGateway(settings.apiKey(), settings.baseUrl(), settings.chatModel(),
                        settings.embeddingModel(), settings.rerankModel(), settings.thinkingEnabled());
            }
            default -> throw new IllegalStateException("RAG_MODE 只支持 live 或 demo。");
        };
    }

    @ConfigurationProperties("rag")
    record Settings(String mode, String apiKey, String workspaceId, String region,
            String chatModel, String embeddingModel, String rerankModel, boolean thinkingEnabled) {
        private static final Set<String> REGIONS = Set.of("cn-beijing", "cn-hongkong", "ap-southeast-1",
                "us-east-1", "us-west-1", "ap-northeast-1", "eu-central-1");

        String baseUrl() {
            if (!workspaceId.matches("[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?")) {
                throw new IllegalStateException("请在 .env 填写有效的 DASHSCOPE_WORKSPACE_ID（百炼业务空间 ID）。");
            }
            if (!REGIONS.contains(region)) {
                throw new IllegalStateException("DASHSCOPE_REGION 必须是百炼业务空间所在地域。");
            }
            return "https://" + workspaceId + "." + region + ".maas.aliyuncs.com/api/v1";
        }

        String embeddingIdentity() {
            return mode.equals("demo") ? "demo-bigram-v1" : baseUrl() + "|" + embeddingModel;
        }
    }
}
