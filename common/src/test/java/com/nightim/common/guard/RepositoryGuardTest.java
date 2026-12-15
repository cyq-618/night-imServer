package com.nightim.common.guard;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * 把 AGENTS.md 里可机械校验的工程基线固化成测试： 字段注入、控制台输出、裸线程池与无界队列、@Transactional 位置、日志拼接、迁移命名、yaml 明文密钥 / 内网
 * IP、模块依赖方向、唯一键与已读表形状。 只扫源码与配置，不扫测试与生成代码。
 */
class RepositoryGuardTest {

  private static final List<String> MODULES =
      List.of("common", "gateway", "message", "dispatch", "connect");

  private static final Pattern FIELD_INJECTION = Pattern.compile("@Autowired");
  private static final Pattern CONSOLE_LOGGING = Pattern.compile("System\\.out|printStackTrace");
  private static final Pattern RAW_POOL =
      Pattern.compile(
          "new\\s+ThreadPoolExecutor|Executors\\.newFixedThreadPool|Executors\\.newCachedThreadPool"
              + "|Executors\\.newSingleThreadExecutor|Executors\\.newWorkStealingPool");
  private static final Pattern TRANSACTIONAL = Pattern.compile("@Transactional");
  private static final Pattern LOG_CONCATENATION =
      Pattern.compile("log\\.(trace|debug|info|warn|error)\\([^)]*\\+");
  private static final Pattern UNBOUNDED_QUEUE =
      Pattern.compile("new\\s+LinkedBlockingQueue\\s*(<>)?\\s*\\(\\s*\\)");
  private static final Pattern PLAIN_SECRET =
      Pattern.compile("^\\s*(password|secret|token):\\s*(?!\\$\\{)\\S+");
  private static final Pattern PRIVATE_IP =
      Pattern.compile("192\\.168\\.|10\\.\\d+\\.\\d+\\.\\d+|172\\.(1[6-9]|2\\d|3[01])\\.");

  @Test
  void noFieldInjection() throws IOException {
    assertThat(scan((path, line) -> FIELD_INJECTION.matcher(line).find()))
        .as("字段 @Autowired 违反构造器注入基线")
        .isEmpty();
  }

  @Test
  void noConsoleLogging() throws IOException {
    assertThat(scan((path, line) -> CONSOLE_LOGGING.matcher(line).find()))
        .as("主代码禁止 System.out / printStackTrace")
        .isEmpty();
  }

  @Test
  void noRawThreadPoolOutsideGovernedInfrastructure() throws IOException {
    assertThat(scan((path, line) -> RAW_POOL.matcher(line).find() && !isAllowedPoolOwner(path)))
        .as("业务线程池必须通过 common 的 ExecutorRegistry；仅允许 executor 本身与 metrics 基础设施例外")
        .isEmpty();
  }

  @Test
  void noUnboundedQueues() throws IOException {
    assertThat(
            scan((path, line) -> UNBOUNDED_QUEUE.matcher(line).find() && !isAllowedPoolOwner(path)))
        .as("线程池队列必须有界，禁止 new LinkedBlockingQueue()")
        .isEmpty();
  }

  @Test
  void noLogStringConcatenation() throws IOException {
    assertThat(scan((path, line) -> LOG_CONCATENATION.matcher(line).find()))
        .as("日志必须用 SLF4J 占位符，禁止字符串拼接")
        .isEmpty();
  }

  @Test
  void migrationFilesFollowNaming() throws IOException {
    List<String> violations = new ArrayList<>();
    try (Stream<Path> stream = Files.list(repoRoot().resolve("deploy/migration"))) {
      stream
          .filter(path -> path.toString().endsWith(".sql"))
          .map(path -> path.getFileName().toString())
          .filter(name -> !name.matches("V\\d+__[^\\\\/]+\\.sql"))
          .forEach(violations::add);
    }
    assertThat(violations).as("迁移文件名必须为 V{n}__{描述}.sql").isEmpty();
  }

  @Test
  void configurationUsesEnvironmentPlaceholders() throws IOException {
    List<String> violations = new ArrayList<>();
    for (String module : MODULES) {
      Path resources = repoRoot().resolve(module).resolve("src/main/resources");
      if (!Files.isDirectory(resources)) {
        continue;
      }
      try (Stream<Path> stream = Files.list(resources)) {
        for (Path path : stream.filter(file -> file.toString().endsWith(".yml")).toList()) {
          List<String> lines = Files.readAllLines(path, StandardCharsets.UTF_8);
          for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (PLAIN_SECRET.matcher(line).find() || PRIVATE_IP.matcher(line).find()) {
              violations.add(path.getFileName() + ":" + (i + 1) + ": " + line.trim());
            }
          }
        }
      }
    }
    assertThat(violations).as("yaml 只放 ${ENV} 占位，禁止明文密钥和内网 IP 默认值").isEmpty();
  }

  @Test
  void modulesOnlyDependOnCommon() throws IOException {
    List<String> violations = new ArrayList<>();
    Pattern dependency =
        Pattern.compile(
            "<dependency>\\s*<groupId>com\\.nightim</groupId>\\s*"
                + "<artifactId>([^<]+)</artifactId>",
            Pattern.DOTALL);
    for (String module : MODULES) {
      if ("common".equals(module)) {
        continue;
      }
      Matcher matcher = dependency.matcher(read(repoRoot().resolve(module).resolve("pom.xml")));
      while (matcher.find()) {
        if (!"common".equals(matcher.group(1))) {
          violations.add(module + " -> " + matcher.group(1));
        }
      }
    }
    assertThat(violations).as("模块只能依赖 common，禁止横向依赖其他业务模块").isEmpty();
  }

  @Test
  void transactionalOnlyInServiceSemantics() throws IOException {
    assertThat(scan((path, line) -> TRANSACTIONAL.matcher(line).find() && !isServiceClass(path)))
        .as("@Transactional 只能出现在 Service / PersistenceService 语义的类中")
        .isEmpty();
  }

  @Test
  void clientMsgIdIsGloballyUnique() throws IOException {
    String sql = read(repoRoot().resolve("deploy/migration/V4__im_message.sql"));
    assertThat(sql).contains("UNIQUE KEY uk_client_msg_id (client_msg_id)");
    assertThat(sql)
        .contains("UNIQUE KEY uk_tenant_conversation_seq (tenant_id, conversation_id, seq)");
  }

  @Test
  void readReceiptUsesOneRowPerMessage() throws IOException {
    String sql = read(repoRoot().resolve("deploy/migration/V9__im_message_read_receipt_json.sql"));
    assertThat(sql).contains("read_members JSON");
    assertThat(sql).contains("PRIMARY KEY (tenant_id, message_id)");
  }

  @Test
  void noForbiddenMessageCopyTables() throws IOException {
    List<String> violations = new ArrayList<>();
    try (Stream<Path> stream = Files.list(repoRoot().resolve("deploy/migration"))) {
      stream
          .filter(path -> path.toString().endsWith(".sql"))
          .forEach(
              path -> {
                try {
                  String sql = read(path);
                  if (sql.contains("im_message_delivery")
                      || sql.contains("im_message_recipient")
                      || sql.contains("im_message_outbox")) {
                    violations.add(path.getFileName().toString());
                  }
                } catch (IOException e) {
                  throw new IllegalStateException(e);
                }
              });
    }
    assertThat(violations).as("不创建消息副本/收件人/Outbox 表").isEmpty();
  }

  @Test
  void readReceiptCommandFourteenStaysReserved() throws IOException {
    String proto = read(repoRoot().resolve("common/src/main/proto/im/ws/v1/ws_protocol.proto"));
    assertThat(proto).contains("reserved 14;");
    assertThat(proto).contains("reserved \"READ_RECEIPT\";");
    assertThat(proto).doesNotContain("READ_RECEIPT = 14;");
  }

  @Test
  void noSpringCloudDependencies() throws IOException {
    List<String> violations = new ArrayList<>();
    try (Stream<Path> stream = Files.walk(repoRoot())) {
      stream
          .filter(path -> path.getFileName().toString().equals("pom.xml"))
          .filter(path -> !path.toString().contains("target"))
          .filter(
              path -> {
                try {
                  return read(path).toLowerCase().contains("spring-cloud");
                } catch (IOException e) {
                  throw new IllegalStateException(e);
                }
              })
          .forEach(path -> violations.add(path.toString()));
    }
    assertThat(violations).as("项目不引入 Spring Cloud 全家桶").isEmpty();
  }

  @Test
  void dispatchDoesNotDependOnCoreOrMessage() throws IOException {
    assertThat(foreignImports("dispatch"))
        .as("Dispatch 不查群成员表、不做消息持久化，禁止依赖 core/message")
        .isEmpty();
  }

  @Test
  void connectDoesNotDependOnCoreOrMessage() throws IOException {
    assertThat(foreignImports("connect")).as("Connect 不直接操作核心业务表，禁止依赖 core/message").isEmpty();
  }

  @Test
  void gatewayDoesNotDependOnCoreOrMessage() throws IOException {
    assertThat(foreignImports("gateway")).as("Gateway 不是反向代理、不直接读写消息/会话表，核心调用走 HTTP").isEmpty();
  }

  @Test
  void coreTransactionalMustUseCoreTransactionManager() throws IOException {
    List<String> violations = new ArrayList<>();
    Path coreRoot = repoRoot().resolve("message/src/main/java/com/nightim/core");
    if (Files.isDirectory(coreRoot)) {
      try (Stream<Path> stream = Files.walk(coreRoot)) {
        for (Path path : stream.filter(p -> p.toString().endsWith(".java")).toList()) {
          List<String> lines = Files.readAllLines(path, StandardCharsets.UTF_8);
          String relative = repoRoot().relativize(path).toString().replace('\\', '/');
          for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.matches("^\\s*@Transactional\\b.*")
                && !line.contains("coreTransactionManager")) {
              violations.add(relative + ":" + (i + 1) + ": " + line.trim());
            }
          }
        }
      }
    }
    assertThat(violations)
        .as("core 的 @Transactional 必须显式绑定 coreTransactionManager（独立连接池）")
        .isEmpty();
  }

  @Test
  void mapperScanMustSpecifyAnnotationClass() throws IOException {
    String app =
        read(
            repoRoot()
                .resolve("message/src/main/java/com/nightim/message/MessageApplication.java"));
    assertThat(app).as("@MapperScan 必须指定 annotationClass，避免误扫非 mapper 接口").contains("@MapperScan");
    assertThat(app).contains("annotationClass");
  }

  @Test
  void presenceV2ReadPathHasNoScanKeysOrHscan() throws IOException {
    Pattern forbidden =
        Pattern.compile(
            "\\.scan\\s*\\(|ScanOptions|\\.keys\\s*\\(|\\.hScan\\s*\\(|\\.hscan\\s*\\(");
    List<String> targets =
        List.of(
            "dispatch/src/main/java/com/nightim/dispatch/presence/RedisPresenceRouteLocator.java",
            "dispatch/src/main/java/com/nightim/dispatch/presence/PresenceHashParser.java",
            "dispatch/src/main/java/com/nightim/dispatch/device/RedisDeviceRegistryReader.java");
    List<String> violations = new ArrayList<>();
    for (String target : targets) {
      Path path = repoRoot().resolve(target);
      List<String> lines = Files.readAllLines(path, StandardCharsets.UTF_8);
      for (int i = 0; i < lines.size(); i++) {
        if (forbidden.matcher(lines.get(i)).find()) {
          violations.add(target + ":" + (i + 1) + ": " + lines.get(i).trim());
        }
      }
    }
    assertThat(violations)
        .as("V2 读取路径禁止 SCAN / KEYS / HSCAN，旧扫描只允许隔离在 LegacyPresenceScanner")
        .isEmpty();
  }

  @Test
  void presenceV2KeyUsesVersionPrefix() throws IOException {
    String key =
        read(
            repoRoot()
                .resolve("common/src/main/java/com/nightim/common/presence/PresenceKey.java"));
    assertThat(key).contains("PREFIX_V2 = PREFIX + \"v2:\"");
    assertThat(key).contains("memberKeyV2(long tenantId, long memberId)");
  }

  private static String read(Path path) throws IOException {
    return Files.readString(path, StandardCharsets.UTF_8);
  }

  private static List<String> foreignImports(String module) throws IOException {
    List<String> violations = new ArrayList<>();
    Path source = repoRoot().resolve(module).resolve("src/main/java");
    if (!Files.isDirectory(source)) {
      return violations;
    }
    try (Stream<Path> stream = Files.walk(source)) {
      for (Path path : stream.filter(p -> p.toString().endsWith(".java")).toList()) {
        List<String> lines = Files.readAllLines(path, StandardCharsets.UTF_8);
        String relative = repoRoot().relativize(path).toString().replace('\\', '/');
        for (int i = 0; i < lines.size(); i++) {
          String line = lines.get(i);
          if (line.startsWith("import com.nightim.core")
              || line.startsWith("import com.nightim.message")) {
            violations.add(relative + ":" + (i + 1) + ": " + line.trim());
          }
        }
      }
    }
    return violations;
  }

  private static boolean isAllowedPoolOwner(String path) {
    return path.contains("/common/executor/")
        || path.endsWith("/common/metrics/MetricsHttpServer.java");
  }

  private static boolean isServiceClass(String path) {
    return path.contains("/service/")
        || path.endsWith("Service.java")
        || path.endsWith("PersistenceService.java");
  }

  private static List<String> scan(LineRule rule) throws IOException {
    Path root = repoRoot();
    List<String> violations = new ArrayList<>();
    for (Path file : mainJavaFiles(root)) {
      List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
      String relative = root.relativize(file).toString().replace('\\', '/');
      for (int i = 0; i < lines.size(); i++) {
        if (rule.matches(relative, lines.get(i))) {
          violations.add(relative + ":" + (i + 1) + ": " + lines.get(i).trim());
        }
      }
    }
    return violations;
  }

  private static List<Path> mainJavaFiles(Path root) throws IOException {
    List<Path> files = new ArrayList<>();
    for (String module : MODULES) {
      Path source = root.resolve(module).resolve("src/main/java");
      if (!Files.isDirectory(source)) {
        continue;
      }
      try (Stream<Path> stream = Files.walk(source)) {
        stream
            .filter(path -> path.toString().endsWith(".java"))
            .filter(path -> !path.toString().contains("generated"))
            .forEach(files::add);
      }
    }
    return files;
  }

  private static Path repoRoot() {
    Path current = Paths.get("").toAbsolutePath();
    while (current != null) {
      if (Files.exists(current.resolve("AGENTS.md"))) {
        return current;
      }
      current = current.getParent();
    }
    throw new IllegalStateException("找不到仓库根目录（AGENTS.md）");
  }

  @FunctionalInterface
  private interface LineRule {
    boolean matches(String relativePath, String line);
  }
}
