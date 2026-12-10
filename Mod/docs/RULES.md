# 配方治理与归一化系统（替代旧 `builtin_rules.json`）

旧版 v2/v3 文本规则引擎（`builtin_rules.json`、`api/recipe/rule/*`、`RecipeClassifier`）已彻底移除，由以下三层架构替代：

## 1. 纯结构归一化层（`planning/normalize`）
- **`DualTagClassifier`**：基于 `RecipeSystemTags` 与零词表结构拓扑输出 10 个标准 `CanonicalRecipeTag`：
  - `normalProduction`、`packingUnpacking`（需存在双向互逆配方）、`recolor`（16 色词法去色对比）、`variantSwap`（多候选/标签自环互换）、`recycling`（成品词根回收为基础材料）、`resourceGeneration`（零消耗输入产出）、`catalyticLoop`、`containerTransfer`、`suspiciousJei`、`junkOrDuplicate`。
- **`JeiRecipeNormalizer`**：负责目录级归一化，包括跨系统原生镜像去重、批量汇集（Mass-Sink，同系统同主产出 ≥64 条不同输入自动标 `recycling`）、MineColonies 视图镜像区分、置信度评估以及唯一生产者孤儿保护。

## 2. 系统语义标签与 SPI 层（`RecipeSystemTags` + `RecipeMetadataEnricher`）
- 原版系统与 JEI 兜底插件（`InternalPlugin`、`JeiFallbackRecipeSystemPlugin`）直接声明 `displayOnly`（如燃料、铁砧）与 `mirrorDuplicate`（原版 JEI 镜像）。
- 三方模组可通过 `CirrusPlugin.registerRecipeSystemTag` 或 `RecipeMetadataEnricher` SPI 声明系统级或配方级元数据。

## 3. 整合包治理协议（`planning/governance`）
整合包作者不再手写正则或 AST 规则，直接在游戏内设计并导出强类型 JSON（`ModpackGovernanceDocument`, `schemaVersion = 1`）：
- **游戏内入口**：
  - **规则工作台（`GuidanceRulesStudioPanel`）**：开启「作者模式」后新建规则默认归入 `GuidanceScope.modpackDefault`，支持查看/删除 `JeiNormalizationPatch` 并一键「导出整合包」或「重载预设」。
  - **可疑 JEI 审核卡（`DecisionPointDetector.suspiciousJeiVerify`）**：规划遇到可疑 JEI 展示页时一键信任或禁用整个分类。
  - **命令**：`/cirrus governance export [packId]`（导出到 `config/calculator_cirrus/modpack_governance.json`）、`/cirrus governance export_datapack [packId]`（导出数据包结构）、`/cirrus governance reload`（重载并触发规划图重建）。
- **加载优先级（低 → 高）**：
  1. 内置极简展示页补丁（`assets/calculator_cirrus/governance/default_display_patches.json`）
  2. 数据包 `data/<namespace>/cirrus/governance/*.json`
  3. 整合包配置 `config/calculator_cirrus/modpack_governance.json`
  4. 存档层 `worldSave`（`WorldFacilityRegistry`）→ 会话层 `session` → 单次查询 `queryLocal`
