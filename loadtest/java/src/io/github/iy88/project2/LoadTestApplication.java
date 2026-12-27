package io.github.iy88.project2;

import io.github.iy88.project2.course.contracts.model.GenerationProvider;
import io.github.iy88.project2.llm.TextEmbeddingModel;
import io.github.iy88.project2.smtp.MailDelivery;
import io.github.iy88.project2.model.ModelProviderLimiter;
import io.github.iy88.project2.qa.execution.RedisModelProviderLimiter;
import tools.jackson.databind.json.JsonMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.function.Supplier;
import loadtest.replay.ReplayProvider;
import loadtest.replay.ReplayStudyMetrics;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.SpringApplication;

public final class LoadTestApplication {
    private LoadTestApplication() {
    }

    public static void main(String[] args) {
        try {
            run(args);
        } catch (Exception failure) {
            for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                System.err.println("Load-test application start failure: " + cause.getClass().getSimpleName());
                // Keep boot failures diagnosable without logging messages that could contain configuration.
                for (var frame : cause.getStackTrace()) {
                    if (frame.getClassName().startsWith("loadtest.")
                            || frame.getClassName().equals(LoadTestApplication.class.getName())) {
                        System.err.println("Replay location: " + frame.getClassName() + ":" + frame.getLineNumber());
                        break;
                    }
                }
                if (cause instanceof org.springframework.beans.factory.BeanCreationException bean
                        && bean.getBeanName() != null && bean.getBeanName().matches("[A-Za-z0-9._-]+")) {
                    System.err.println("Bean: " + bean.getBeanName());
                }
            }
            System.exit(1);
        }
    }

    private static void run(String[] args) throws IOException {
        var arguments = new DefaultApplicationArguments(args);
        List<String> files = arguments.getOptionValues("env-file");
        if (files == null || files.size() != 1
                || !Path.of(files.getFirst()).toRealPath().getFileName().toString().equals(".env.loadtest")) {
            throw new IllegalArgumentException("Use the isolated .env.loadtest file");
        }
        Path run = Path.of(files.getFirst()).toRealPath().getParent();
        var envFile = ApplicationEnvFile.load(args);
        if (!"dev".equals(envFile.mode())) {
            throw new IllegalArgumentException("Use APP_ENV=dev for load tests");
        }
        var application = new SpringApplication(Project2Application.class);
        boolean study = "true".equals(System.getenv("LOADTEST_STUDY_METRICS"));
        if (study) {
            application.addPrimarySources(List.of(ReplayStudyMetrics.class));
        }
        application.setAdditionalProfiles(envFile.mode());
        application.setRegisterShutdownHook(true);
        application.addInitializers(context -> {
            var environment = context.getEnvironment();
            envFile.applyTo(environment);
            String role = environment.getRequiredProperty("APP_ROLE");
            var replay = ReplayProvider.fromClasspath(environment.getRequiredProperty("DASHSCOPE_GENERAL_MODEL"),
                    environment.getProperty("loadtest.replay-speed", Double.class, 1.0),
                    environment.getProperty("loadtest.replay-fault", "none"),
                    environment.getProperty("loadtest.replay-fault-every", Integer.class, 1),
                    environment.getProperty("loadtest.replay-fault-timeout-ms", Integer.class, 1_500));
            if (!"none".equals(environment.getProperty("loadtest.replay-fault", "none"))) {
                // Keep file I/O off the measured path. Each JVM writes its own count.
                Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                    try {
                        Path counts = run.resolve("injections-" + ProcessHandle.current().pid() + ".json");
                        Files.writeString(counts, Long.toString(replay.injectionCount()), StandardOpenOption.CREATE_NEW);
                    } catch (IOException failure) {
                        System.err.println("Failed to write injection count");
                    }
                }));
            }
            if (environment.getProperty("loadtest.watch-stdin", Boolean.class, false)) {
                Thread.ofVirtual().name("loadtest-parent-watch").start(LoadTestApplication::exitOnParentClose);
            }
            // Bean factory post-processing follows configuration declaration and precedes instantiation.
            context.addBeanFactoryPostProcessor(beanFactory -> {
                var registry = (BeanDefinitionRegistry) beanFactory;
                replace(registry, "textEmbeddingModel", TextEmbeddingModel.class, () -> replay::embed);
                if ("worker".equals(role)) {
                    replace(registry, "generationProvider", GenerationProvider.class, () -> replay);
                    replace(registry, "accountSmtpDelivery", MailDelivery.class, () -> LoadTestApplication::discardMail);
                }
            });
        });
        var context = application.run(args);
        if (study) {
            context.getBean(ReplayStudyMetrics.class).start(context, run);
        }
        var limiter = context.getBeanProvider(ModelProviderLimiter.class).getIfAvailable();
        if (limiter != null) {
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                Path counts = run.resolve("admission-" + ProcessHandle.current().pid() + ".json");
                try {
                    Files.writeString(counts, JsonMapper.builder().build().writeValueAsString(
                            ((RedisModelProviderLimiter) limiter).admissionCounters()), StandardOpenOption.CREATE_NEW);
                } catch (IOException failure) {
                    System.err.println("Failed to write admission totals");
                }
            }));
        }
    }

    private static MailDelivery.Result discardMail(String recipient, String subject, String html,
            java.util.function.BooleanSupplier beginSubmission) {
        return beginSubmission.getAsBoolean() ? MailDelivery.Result.ACCEPTED : MailDelivery.Result.NOT_SENT;
    }

    private static <T> void replace(BeanDefinitionRegistry registry, String name, Class<T> type,
            Supplier<T> supplier) {
        if (!registry.containsBeanDefinition(name)) {
            throw new IllegalStateException("Replay boundary missing: " + name);
        }
        registry.removeBeanDefinition(name);
        registry.registerBeanDefinition(name, new RootBeanDefinition(type, supplier));
    }

    private static void exitOnParentClose() {
        try {
            while (System.in.read() != -1) {
                // Parent holds the pipe open for the lifetime of this process.
            }
        } catch (IOException ignored) {
            // A broken control pipe is equivalent to parent shutdown.
        }
        System.exit(0);
    }
}
