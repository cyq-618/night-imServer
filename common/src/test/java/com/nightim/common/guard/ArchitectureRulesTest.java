package com.nightim.common.guard;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noFields;
import static com.tngtech.archunit.library.GeneralCodingRules.NO_CLASSES_SHOULD_ACCESS_STANDARD_STREAMS;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import org.springframework.beans.factory.annotation.Autowired;

/** 用 ArchUnit 在字节码层面校验 common 模块的架构约束。 只扫描主代码，测试代码不参与规则判断。 */
@AnalyzeClasses(
    packages = "com.nightim.common",
    importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureRulesTest {

  /** common 是被所有服务依赖的底层模块，禁止反向依赖任何业务模块。 */
  @ArchTest
  static final ArchRule commonMustNotDependOnServiceModules =
      noClasses()
          .that()
          .resideInAPackage("com.nightim.common..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "com.nightim.gateway..",
              "com.nightim.core..",
              "com.nightim.message..",
              "com.nightim.dispatch..",
              "com.nightim.connect..");

  /** 统一构造器注入，禁止字段注入。 */
  @ArchTest
  static final ArchRule noFieldInjection = noFields().should().beAnnotatedWith(Autowired.class);

  /** 统一 SLF4J 日志，禁止直接写标准输出。 */
  @ArchTest static final ArchRule noStandardStreams = NO_CLASSES_SHOULD_ACCESS_STANDARD_STREAMS;

  /** 日志门面只允许 SLF4J，禁止混用 java.util.logging。 */
  @ArchTest
  static final ArchRule loggingMustUseSlf4j =
      noClasses().should().dependOnClassesThat().resideInAPackage("java.util.logging..");
}
