package xyz.wewin.autumn.data.using.support;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * 启动前把 {@code spring.sql.init.schema-locations} 里声明的「文件系统建表脚本」补齐。
 *
 * <p>建表脚本按约定放在模块的 {@code sql/} 目录、用 {@code file:./sql/xxx.sql} 读，
 * 好处是改 DDL 不用重编、也不用给 native-image 登记资源 hint；代价是<b>工作目录必须能看到 sql/</b>。
 * 直接在 {@code target/} 目录下跑可执行文件（或 jar）时，工作目录里没有 sql/，
 * Spring 的 {@code DataSourceScriptDatabaseInitializer} 会在 refresh 阶段抛
 * {@code No schema scripts found at location 'file:./sql/...'}。</p>
 *
 * <p>这里在容器 refresh 之前（{@link ApplicationContextInitializer}）做一次兜底：
 * <ol>
 *     <li>脚本已存在：什么都不做，正常启动；</li>
 *     <li>脚本缺失：在「工作目录 → 工作目录的上一级 → 可执行文件所在目录 → 它的上一级」里找同名脚本，
 *         找到就复制过去（并建好父目录）。这样从模块根目录、从 target/、把可执行文件单独拷到别处再跑，
 *         都能拿到脚本；</li>
 *     <li>都找不到：直接给出可操作的报错，而不是让 Spring 抛一句只有路径的异常。</li>
 * </ol>
 * 复制只在文件缺失时发生，不会覆盖手工改过的脚本。</p>
 *
 * <p>不读 classpath：镜像里只留代码、脚本始终走文件系统，避免 native 下再为业务资源登记 hint。</p>
 */
public class SchemaScriptProvisioner implements ApplicationContextInitializer<ConfigurableApplicationContext> {

    private static final Logger log = LoggerFactory.getLogger(SchemaScriptProvisioner.class);

    /** 与 Spring Boot 的 SQL 初始化配置同名，由 boot 在 refresh 阶段消费 */
    private static final String LOCATIONS_PROPERTY = "spring.sql.init.schema-locations";

    private static final String FILE_PREFIX = "file:";

    private static final String OPTIONAL_PREFIX = "optional:";

    @Override
    public void initialize(ConfigurableApplicationContext context) {
        // 显式关掉 SQL 初始化时不动文件：缺脚本也不该拦住启动
        if ("never".equalsIgnoreCase(context.getEnvironment().getProperty("spring.sql.init.mode", "embedded"))) {
            log.debug("[schema-init] spring.sql.init.mode=never，跳过建表脚本补齐");
            return;
        }
        provision(context.getEnvironment().getProperty(LOCATIONS_PROPERTY),
                Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize(),
                executableDirectory());
    }

    /**
     * 补齐配置里声明的文件系统脚本。
     *
     * @param locations     schema-locations 原始值（支持逗号分隔、file: 与 optional: 前缀）
     * @param workDir       当前工作目录（一般是进程启动目录）
     * @param executableDir 可执行文件所在目录（JVM 模式下是 java 可执行文件目录，native 下是镜像自身所在目录）
     * @return 实际存在的脚本路径（按声明顺序）
     */
    static List<Path> provision(String locations, Path workDir, Path executableDir) {
        List<Path> resolved = new ArrayList<>();
        if (locations == null || locations.isBlank()) {
            return resolved;
        }
        List<Path> roots = seedRoots(workDir, executableDir);
        for (String raw : locations.split(",")) {
            String location = raw.trim();
            if (location.isEmpty()) {
                continue;
            }
            boolean optional = location.startsWith(OPTIONAL_PREFIX);
            if (optional) {
                location = location.substring(OPTIONAL_PREFIX.length()).trim();
            }
            if (!location.startsWith(FILE_PREFIX)) {
                // classpath:/http: 等交给 Spring 自己处理，这里只管文件系统
                continue;
            }
            Path script = resolve(location.substring(FILE_PREFIX.length()).trim(), workDir);
            if (Files.isRegularFile(script)) {
                resolved.add(script);
                continue;
            }
            if (optional) {
                log.debug("[schema-init] 可选脚本不存在，跳过: {}", script);
                continue;
            }
            Path seed = findSeed(script, roots);
            if (seed != null) {
                copy(seed, script);
                resolved.add(script);
                continue;
            }
            throw new IllegalStateException(missingMessage(script, roots));
        }
        return resolved;
    }

    /** 候选种子目录：工作目录、其上一级、可执行文件目录、其上一级（去重、去空） */
    private static List<Path> seedRoots(Path workDir, Path executableDir) {
        Set<Path> roots = new LinkedHashSet<>();
        addRoot(roots, workDir);
        addRoot(roots, workDir == null ? null : workDir.getParent());
        addRoot(roots, executableDir);
        addRoot(roots, executableDir == null ? null : executableDir.getParent());
        return new ArrayList<>(roots);
    }

    private static void addRoot(Set<Path> roots, Path root) {
        if (root != null) {
            roots.add(root.toAbsolutePath().normalize());
        }
    }

    private static Path resolve(String path, Path workDir) {
        Path value = Path.of(path);
        if (value.isAbsolute()) {
            return value.normalize();
        }
        Path base = workDir == null ? Path.of("").toAbsolutePath() : workDir;
        return base.resolve(value).normalize();
    }

    /** 在候选根目录里找同名脚本；命中第一个就返回 */
    private static Path findSeed(Path script, List<Path> roots) {
        Path relative = relativeToAny(script, roots);
        for (Path root : roots) {
            Path candidate = root.resolve(relative).normalize();
            if (!candidate.equals(script) && Files.isRegularFile(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * 取脚本相对某个候选根目录的路径：脚本声明成 ./sql/xxx.sql 时，
     * 目标一般落在工作目录下，取相对路径（sql/xxx.sql）再往其他根目录拼即可；
     * 脚本是绝对路径且不在任何根目录下时退化成按文件名找。
     */
    private static Path relativeToAny(Path script, List<Path> roots) {
        for (Path root : roots) {
            if (script.startsWith(root)) {
                return root.relativize(script);
            }
        }
        return script.getFileName();
    }

    private static void copy(Path seed, Path target) {
        try {
            Path parent = target.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.copy(seed, target, StandardCopyOption.REPLACE_EXISTING);
            log.info("[schema-init] 建表脚本缺失，已从 {} 复制到 {}", seed, target);
        } catch (IOException e) {
            throw new IllegalStateException("[schema-init] 复制建表脚本失败: " + seed + " -> " + target, e);
        }
    }

    private static String missingMessage(Path script, List<Path> roots) {
        return "[schema-init] 找不到建表脚本: file:" + script
                + System.lineSeparator() + "  已查找目录: " + roots
                + System.lineSeparator() + "  处理方式（任选其一）："
                + System.lineSeparator() + "    1) 把模块的 sql/ 目录拷到工作目录（mvn package 会自动复制到 target/sql）；"
                + System.lineSeparator() + "    2) 在模块目录下启动可执行文件 / jar；"
                + System.lineSeparator() + "    3) 用 -Dspring.sql.init.schema-locations=file:<绝对路径> 指定脚本位置。";
    }

    /** native 下是可执行文件自身目录；JVM 模式下是 java 所在目录，用作附加候选，找不到就跳过 */
    private static Path executableDirectory() {
        try {
            Optional<String> command = ProcessHandle.current().info().command();
            if (command.isPresent()) {
                Path parent = Path.of(command.get()).toAbsolutePath().getParent();
                if (parent != null) {
                    return parent.normalize();
                }
            }
        } catch (RuntimeException e) {
            log.debug("[schema-init] 无法解析可执行文件目录: {}", e.getMessage());
        }
        return null;
    }
}
