# CalculatorCirrus Mod Integration Authoring Guide (Agent Playbook)

This guide instructs AI coding agents and contributors how to author, extend, and verify mod integrations in `CalculatorCirrus/Integration` (Minecraft `1.21.1` / NeoForge).

---

## 1. Non-Negotiable Rules & Architectural Invariants

Before writing a single line of code, enforce all of the following hard constraints:

1. **ZERO REFLECTION — strictly forbidden everywhere.**
   - Never use `java.lang.reflect.*`, `Class.forName`, `getDeclaredField`, `getDeclaredMethod`, `getField`, `getMethod`, or `setAccessible`.
   - Always compile against real `1.21.1` NeoForge mod artifacts inside an isolated sourceSet (`Integration/src/<mod>/java`) and call their real Java APIs directly.
   - For private/package-private fields or methods in a target mod, use **AccessTransformers** (Section 3.1) or **Mixin `@Accessor`/`@Invoker`** (Section 3.2).
2. **JEI is a required dependency.**
   - `Integration/src/main/templates/META-INF/neoforge.mods.toml` declares `jei` as `type = "required"`.
   - Never write `isJeiLoaded()` guards or reflection-based JEI fallbacks.
3. **Strongly-typed mod references only — no raw string item/block IDs.**
   - Pass real `ItemLike`, `ItemStack`, `Supplier<? extends ItemLike>`, `DeferredHolder`, or `ItemDefinition` values into `MachineEntries.of(...)`.
   - Only use `MachineEntries.ofId(ResourceLocation)` (strictly validated) if a mod truly exposes no Java constant for an item/block. Never hardcode `"mod:item"` strings to dodge compile dependencies.
4. **Strict classloading isolation.**
   - Every `@PluginMarker` class (`*Plugin` / `*ClientPlugin`) is instantiated unconditionally by CloudLib at startup.
   - **A `@PluginMarker` class MUST NEVER import any class from the target mod.** Only import `dev.vfyjxf.cirrus.integration.common.*`, `dev.vfyjxf.cirrus.util.*`, and `dev.vfyjxf.cloudlib.*`.
   - Put all target-mod imports inside a package-private `*Registrar implements IntegrationRegistrar` instantiated lazily via `IntegrationFeature.of(metadata, MyModRegistrar::new)`.
5. **Project boundary invariants.**
   - **Never modify `CloudLib-Standalone`.**
   - **INV-01**: Never introduce `chance`, `probability`, or `probabilistic` symbols/logic into `Mod/src/main/java/dev/vfyjxf/cirrus/api/planning` or `Mod/src/main/java/dev/vfyjxf/cirrus/planning/core`.
   - If you touch any file in `Mod`, run `:Mod:spotlessApply` in its **own** Gradle invocation before `:Mod:check`. Spotless enforces `noFullyQualifiedNames` (including Javadoc and tests), NullAway runs on main & test compilation, and `pmdMain` must have 0 violations.

---

## 2. Pre-Flight Discovery: Inspect Real Mod Jars Before Coding

Never guess method names, recipe field types, machine block constants, or JEI category UIDs. Always inspect the actual dependency jars cached by Gradle.

### Step 2.1: Add an Isolated SourceSet & `compileOnly` Dependencies

1. Add the version property to `CalculatorCirrus/gradle.properties` (prefer Modrinth Maven `maven.modrinth:<slug>:<version>`, CurseMaven `curse.maven:<slug>-<projectId>:<fileId>`, or official Maven such as `modmaven.dev`).
2. In `CalculatorCirrus/Integration/build.gradle`:
   - Add `'<mod>'` to `def integrationNames = [ ... ]`.
   - Add `<mod>CompileOnly(...)` entries with `transitive = false` for mod jars (so transitive mod deps don't leak or fail resolution; explicitly add required library mods such as `titanium`, `cucumber`, `placebo`, `lodestone`, `glodium`, `ae2addonlib`).
   - Note: `CalculatorCirrus/build.gradle` already scopes `cursemaven.com` and `api.modrinth.com/maven` with `exclusiveContent`, and scopes `https://maven.minecraftforge.net/` to `net.minecraftforge` for AccessTransformers.
3. In `CalculatorCirrus/Integration/src/main/templates/META-INF/neoforge.mods.toml`, add an optional dependency block so NeoForge loads Cirrus Integration after the target mod:
   ```toml
   [[dependencies.cirrus_integration]]
   modId = "<modid>"
   type = "optional"
   ordering = "AFTER"
   side = "BOTH"
   ```

### Step 2.2: Inspect the Target Mod Jar with `javap`

After Gradle resolves the jar into `~/.gradle/caches/modules-2/files-2.1/`, run a quick inspection script to verify **five things**:

1. **All `RecipeType` / `Recipe` implementations**:
   - Check which recipes are registered in Minecraft's `RecipeManager` (`RecipeType<T>`).
   - Check every field/getter visibility (`javap -p`). Note any `private` fields lacking public getters (candidates for AccessTransformer).
2. **Special `CraftingRecipe` / `CustomRecipe` / `SmithingRecipe` subclasses**:
   - Mods frequently inject custom `CraftingRecipe` or `SmithingRecipe` subclasses (e.g., `MekanismShapedRecipe`, `ShapedTransferComponentsRecipe`, `SizedUpgradeRecipe`, `StorageCellUpgradeRecipe`, `ConfigWipeRecipe`, `FluxStorageRecipe`).
   - These **must** be handled via a `RecipeSystemExtension` on `CraftingRecipeSystem.key` or `SmithingRecipeSystem.key` — never by creating a duplicate crafting system.
3. **Non-`RecipeManager` mechanics**:
   - Check the mod's JEI plugin (`registerRecipes`) to see if it synthesizes recipes from tags or hardcoded machine constants (e.g., Industrial Foregoing's `OreWasher`/`FermentationStation`/`FluidSieve` and `LatexProcessing`, Flux Networks' `CreatingFlux`, AE2's `CertusGrowth`/`Condenser`).
4. **Machine/catalyst blocks & items**:
   - Inspect the mod's `Blocks` / `Items` / `Singletons` registry classes to get the exact typed constants.
5. **Exact JEI Category UIDs**:
   - Inspect the mod's `IModPlugin` / `IRecipeCategory` classes with `javap -p -c` to extract the **exact** `ResourceLocation` strings registered with JEI.
   - Example pitfall: Extended Crafting's recipe type is `ender_crafter`, but its JEI category UID is `extendedcrafting:ender_crafting` (not `ender_crafter`). Always verify from bytecode!

---

## 3. Opening Private Mod APIs Without Reflection

### 3.1 Preferred: AccessTransformer for Target Mods (`net.minecraftforge.accesstransformers`)

When a target mod class has a `private` or package-private field/method needed by an integration (such as Cucumber's `ShapedTransferComponentsRecipe.transferSlot` and `ShapedTransferDamageRecipe.transferComponents`), use Gradle compile-time AT + NeoForge runtime AT:

1. **Add the AT line** to `Integration/src/main/resources/META-INF/accesstransformer.cfg`:
   ```cfg
   public com.blakebr0.cucumber.crafting.recipe.ShapedTransferComponentsRecipe transferSlot
   public com.blakebr0.cucumber.crafting.recipe.ShapedTransferDamageRecipe transferComponents
   ```
   *(NeoForge safely ignores AT entries targeting optional mods that are not installed at runtime.)*
2. **Ensure `neoforge.mods.toml` declares the AT file** (already configured in `Integration/src/main/templates/META-INF/neoforge.mods.toml`):
   ```toml
   [[accessTransformers]]
   file = "META-INF/accesstransformer.cfg"
   ```
3. **Attach the AT transform to the specific mod dependency** in `Integration/build.gradle` (plugin `net.minecraftforge.accesstransformers` `5.0.3` is already applied):
   ```groovy
   extendedcraftingCompileOnly("maven.modrinth:cucumber:${cucumber_version}") {
       transitive = false
       accessTransformers.configure(it) {
           config = project.file('src/main/resources/META-INF/accesstransformer.cfg')
       }
   }
   ```
4. **Verify**: Run `./CalculatorCirrus/gradlew -p CalculatorCirrus :Integration:compile<Mod>Java` and access the field directly in Java.

> Note on Gradle `sourceSets.main`: `JavaPlugin` already includes `src/main/resources` on `sourceSets.main`. Do not re-add `resources.srcDir 'src/main/resources'` in `Integration/build.gradle`, or `:Integration:processResources` will fail with a duplicate `META-INF/accesstransformer.cfg` entry.

### 3.2 When to Use Mixin (`@Accessor` / `@Invoker`)

Use Mixin only when:
- Widening access inside Minecraft/NeoForge itself (see `Mod/src/main/java/dev/vfyjxf/cirrus/mixin/SmithingTransformRecipeAccessor.java`), OR
- You need behavioral injection/hooks rather than simple member visibility.

---

## 4. Plugin & Metadata Guard Pattern (Classloading-Safe Entry)

The shared integration toolkit lives in `Integration/src/main/java/dev/vfyjxf/cirrus/integration/common/`:
- `meta/IntegrationMetadata.java`, `ModDependency.java`, `LoadCondition.java`, `MetadataWitness.java`, `ModEnvironment.java`, `IntegrationGuard.java`
- `IntegrationPlugin.java`, `IntegrationClientPlugin.java`
- `IntegrationFeature.java`, `ClientIntegrationFeature.java`
- `IntegrationRegistrar.java`, `ClientIntegrationRegistrar.java`
- `MachineEntries.java`, `JeiCategoryNamespaces.java`

### 4.1 Entry Plugin Template (`MyModPlugin.java`)

```java
package dev.vfyjxf.cirrus.integration.mymod;

import dev.vfyjxf.cirrus.integration.common.IntegrationFeature;
import dev.vfyjxf.cirrus.integration.common.IntegrationPlugin;
import dev.vfyjxf.cirrus.integration.common.meta.IntegrationMetadata;
import dev.vfyjxf.cirrus.util.CirrusNamespaces;
import dev.vfyjxf.cloudlib.api.plugin.PluginMarker;
import dev.vfyjxf.cloudlib.api.util.Namespace;

@PluginMarker
public final class MyModPlugin extends IntegrationPlugin {

    public static final Namespace id = CirrusNamespaces.ofMod("integration/mymod");
    private static final String modId = "mymod";

    public MyModPlugin() {
        super(
            IntegrationMetadata.builder(id).whenModLoaded(modId).build(),
            IntegrationFeature.of(
                IntegrationMetadata.builder(id).whenModLoaded(modId).build(),
                MyModRegistrar::new
            )
        );
    }
}
```

### 4.2 Multi-Mod / Addon Gating Pattern

When one sourceSet integrates a base mod plus optional addons (like `ae2` + `extendedae` + `advanced_ae`, or `mekanism` + `mekanismgenerators`, or `apotheosis` + `apothic_enchanting`), pass multiple `IntegrationFeature`s to `super(...)` with independent `IntegrationMetadata` guards:

- Reference: `Integration/src/ae2/java/dev/vfyjxf/cirrus/integration/ae2/Ae2Plugin.java`
- Reference: `Integration/src/apotheosis/java/dev/vfyjxf/cirrus/integration/apotheosis/ApotheosisPlugin.java`

Use `whenModVersion(modId, "[min,)")` or custom `when(LoadCondition)` / `witness(MetadataWitness)` if a feature requires a minimum mod version or extra runtime predicate.

### 4.3 Isolated Registrar Template (`MyModRegistrar.java`)

```java
package dev.vfyjxf.cirrus.integration.mymod;

import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemTags;
import dev.vfyjxf.cirrus.api.register.MachineEntryRegister;
import dev.vfyjxf.cirrus.api.register.RecipeSystemRegister;
import dev.vfyjxf.cirrus.api.register.RecipeSystemTagRegister;
import dev.vfyjxf.cirrus.integration.common.IntegrationRegistrar;
import dev.vfyjxf.cirrus.integration.common.JeiCategoryNamespaces;
import dev.vfyjxf.cirrus.integration.common.MachineEntries;

final class MyModRegistrar implements IntegrationRegistrar {

    private static final String modId = "mymod";

    @Override
    public void registerRecipeSystem(RecipeSystemRegister register) {
        register.registerSystem(new MyMachineRecipeSystem());
        // Register extensions on vanilla or mod keys here:
        // register.registerExtension(CraftingRecipeSystem.key, new MyModCraftingExtension());
    }

    @Override
    public void registerMachineEntry(MachineEntryRegister register) {
        register.registerMachineForSystem(
            MyMachineRecipeSystem.systemId,
            MachineEntries.of(MyModBlocks.MY_MACHINE)
        );
    }

    @Override
    public void registerRecipeSystemTag(RecipeSystemTagRegister register) {
        register.registerSystemTagEntry(RecipeSystemTags.automatable, MyMachineRecipeSystem.systemId);
        JeiCategoryNamespaces.markMirrorDuplicate(register, modId, "my_jei_category_path");
    }
}
```

---

## 5. Authoring Native `RecipeSystem`s

### 5.1 Choosing the Right Base Class

| Scenario | Base Class | Reference Implementation |
| :--- | :--- | :--- |
| Standard `RecipeManager` recipe (`RecipeType<T>`) | `BasicVanillaSystem<T>` | `CompressorRecipeSystem`, `InscriberRecipeSystem`, `RuneworkingRecipeSystem` |
| `RecipeType<T>` stored in a `DeferredHolder` or late-init field | `BasicVanillaSystem<T>` with `Supplier<? extends RecipeType<T>>` | `StoneWorkGenerateRecipeSystem`, `CrystalFixerRecipeSystem` |
| Multiple systems sharing one `RecipeType<T>` (e.g. table tiers) | `BasicVanillaSystem<T>` with `Predicate<RecipeHolder<T>>` filter | `ExtendedTableRecipeSystem` (`RecipeApi` indexes via `ImmutableListMultimap`) |
| Non-`RecipeManager` / tag-derived / world mechanic | `BasicRecipeSystem<R>` | `LatexProcessingRecipeSystem`, `OreProcessingRecipeSystems`, `CertusGrowthRecipeSystem`, `CreatingFluxRecipeSystem` |
| Mod custom `CraftingRecipe` or `SmithingRecipe` subclass | **Do NOT create a new system** — write a `RecipeSystemExtension` | `MekanismCraftingExtension`, `CucumberCraftingExtension`, `ApotheosisSmithingExtension` |
| Purely dynamic / arbitrary-input repair, salvaging-without-static-output, or config-wipe | **Skip** (or reject via `RecipeSystemExtension`) | `BinRecipe`, `ConfigWipeRecipe`, `PasteRepairItemRecipe`, `PurityUpgradeRecipe`, `SpiritRepairRecipe` |

### 5.2 Modeling Inputs, Outputs, Catalysts, Grids & Chances

- **Always return `null` from `routingView(...)`** unless you have a verified lightweight fast path that loses zero semantic data; returning `null` routes cleanly through `resolveFallback(...)` and the `RecipeProjection` + `RecipeSystemExtension` pipeline.
- **Standard consumed inputs**:
  - `InputContent.fromItemIngredient(ingredient)` / `fromItemIngredient(ingredient, count)` / `fromItemIngredient(sizedIngredient)`
  - `InputContent.fromItemStack(stack)` / `fromItemTag(tag, count)`
  - `InputContent.fromFluidIngredient(sizedFluidIngredient)` / `fromFluidStack(fluidStack)` / `fromFluidTag(fluidTag, amount)`
  - `InputContent.fromEnergy(fe)` / `InputContent.fromTimeTick(ticks)`
  - Multi-alternative list: `InputContent.fromTypedStackList(CirrusTypes.Contents.itemStack, stacks, count)`
- **Non-consumed catalysts & world-block rules**:
  - Set chance to `RecipeContent.MIN_CHANCE` and tag with `ProjectionTags.of(ProjectionKeys.Tags.catalyst)`:
    ```java
    builder.namedInput(
        "catalyst",
        InputContent.fromItemIngredient(catalyst, 1, RecipeContent.MIN_CHANCE),
        ProjectionAttributes.empty(),
        ProjectionTags.of(ProjectionKeys.Tags.catalyst)
    );
    ```
  - Reference: `CompressorRecipeSystem`, `ExtractorRecipeSystem`, `XyCraftRuleHelper`.
- **Shaped grids**:
  - Call `builder.inputGrid(width, height)` and place inputs with `builder.inputCell(col, row, content)` (zero-based `col = i % width`, `row = i / width`).
  - Reference: `ExtendedTableRecipeSystem`, `EnderCrafterRecipeSystem`.
- **Chance outputs**:
  - Cirrus expects normalized `[0.0f, 1.0f]` (`RecipeContent.MIN_CHANCE` .. `RecipeContent.MAX_CHANCE`).
  - Always check the target mod's scale! Example: XyCraft's `ChanceOutput.chance()` is `byte` `0..100` (divide by `100.0f`), whereas ExtendedAE's `CrystalFixerRecipe.getChance()` is already `0.0..1.0`.
- **Component inheritance (upgrades)**:
  - Tag base input with `ProjectionKeys.Tags.upgradeBase`, tag output with `ProjectionKeys.Tags.upgradeResult`, tag projection with `ProjectionKeys.Tags.componentUpgrade`, and attach:
    ```java
    ComponentInheritanceSpec inheritance = ComponentInheritanceSpec.inheritAll(baseSlot);
    ProjectionAttributes outAttrs = ProjectionAttributes
        .of(ProjectionKeys.componentInheritance, inheritance)
        .with(ProjectionKeys.upgradeSourceSlot, baseSlot);
    ```
  - Use `ComponentInheritanceSpec.inheritOnly(...)` (e.g., `DataComponents.DAMAGE`) or `inheritExcept(...)` (e.g., `DataComponents.TRIM`) when only a subset of components transfers.
- **Disassembly / Salvaging / Destructive systems**:
  - Override `routingHints(...)` with `RecipeScreeningHints.builder().targetOnly().penalty(400).reasonKey("...").build()` and tag the system with `RecipeSystemTags.optIn` so planners never dismantle valuable items mid-chain.
  - Reference: `SalvagingRecipeSystem`, `StorageCellDisassemblyRecipeSystem`.

### 5.3 Machines, Tags, and JEI Mirror Deduplication

1. **Machines**:
   - Implement `conventionMachine()` on every system returning its primary machine via `MachineEntries.of(...)`.
   - Register all machines that can execute the system (including upgraded/auto variants or supporting pedestals) in `registerMachineEntry(...)`.
2. **Tags**:
   - `RecipeSystemTags.automatable`: standard automated machines.
   - `RecipeSystemTags.crafting`: crafting tables / shaped grid crafters.
   - `RecipeSystemTags.oreProcessing`: crushing, crystallizing, ore washing/fermenting/sieving.
   - `RecipeSystemTags.magicRitual`: altars, rituals, runeworking, soul binding.
   - `RecipeSystemTags.worldInteraction`: in-world transforms, fire/drop mechanics, extractors, entropy manipulator.
   - `RecipeSystemTags.grindstone` + `RecipeSystemTags.optIn`: salvaging/recycling/disassembly.
   - Note: `CirrusCatalogAdapter` automatically marks `minecraft:` vanilla systems as `vanilla` and mod systems as `mod_native`.
3. **JEI Mirror Deduplication**:
   - Whenever you implement a native `RecipeSystem` that covers a mod's JEI category, **always** register `JeiCategoryNamespaces.markMirrorDuplicate(register, modId, "<jei_category_path>", ...)` so Cirrus's JEI mirror bridge does not duplicate those recipes.
   - Verify every `<jei_category_path>` against the mod's JEI plugin bytecode (Section 2.2).

---

## 6. Authoring `RecipeSystemExtension`s

Extensions attach to an existing system via its `RecipeSystemKey<R>`:
- Vanilla crafting: `CraftingRecipeSystem.key` (`RecipeHolder<CraftingRecipe>`)
- Vanilla smithing: `SmithingRecipeSystem.key` (`RecipeHolder<SmithingRecipe>`)
- Any mod system: expose `public static final RecipeSystemKey<RecipeHolder<MyRecipe>> key = RecipeSystemKey.ofHolder(systemId);` on your system class.

### 6.1 The 5 Extension Aspects

Always declare **only** the `ExtensionAspect`s your extension actually implements in `aspects()`, and keep `matches(R)` fast (simple `instanceof` or lightweight field check):

| Aspect | Method | Purpose | Reference |
| :--- | :--- | :--- | :--- |
| `parseOverride` | `resolveOverride(ctx, recipe)` | Replace base parsing (`ParseDecision.resolved(proj)`) or reject dynamic/self-loop recipes (`ParseDecision.rejected(ResolveError.unsupported)`), or `ParseDecision.pass()`. | `ApotheosisSmithingExtension`, `Ae2CraftingExtension`, `FluxNetworksCraftingExtension`, `OccultismCraftingExtension` |
| `projectionAugment` | `augment(ctx, recipe, current)` | Enrich an already-parsed `RecipeProjection` (e.g., attach `ComponentInheritanceSpec`, `upgradeBase`/`upgradeResult` tags, extra slots). | `MekanismCraftingExtension`, `CucumberCraftingExtension`, `FluxNetworksCraftingExtension` |
| `recipeConstraint` | `recipeConstraint(recipe)` | Attach deterministic constraint descriptors (stats, biomes, depth, ritual pentacles, stages, mode, durability). | `EnchantingStatConstraintExtension`, `LaserDrillConstraintExtension`, `XyCraftRuleHelper.StageConstraintExtension`, `EntropyRecipeSystem.ModeConstraintExtension` |
| `machinePolicy` | `machinePolicy(recipe)` | Add extra allowed machines (`MachinePolicy.add(...)`) or restrict to a tier subset (`MachinePolicy.restrictTo(...)`). | `ExtendedTableRecipeSystem.HigherTierTablePolicyExtension`, `OccultismCrushingRecipeSystem.TierMachinePolicyExtension`, `OccultismSpiritTradeRecipeSystem.TraderConstraintExtension` |
| `screeningHints` | `screeningHints(recipe)` | Override per-recipe screening hints (penalty, `targetOnly`, `optIn`). | `RecipeScreeningHints` |

### 6.2 Ordering & Registration

- Use `ExtensionOrder.early()` for extensions that reject unsupported recipes or override parsing before default handlers.
- Register extensions inside `IntegrationRegistrar#registerRecipeSystem`:
  ```java
  register.registerExtension(CraftingRecipeSystem.key, new MyModCraftingExtension());
  register.registerExtension(SmithingRecipeSystem.key, new MyModSmithingExtension());
  register.registerExtension(MyMachineRecipeSystem.key, new MyMachineRecipeSystem.TierPolicyExtension());
  ```

---

## 7. Agent Verification Checklist

Before reporting a new or updated integration as complete, execute every check below:

### 7.1 Static Compliance Audit

Run a search across `CalculatorCirrus/Integration/src` confirming **zero** matches for:
- `java\.lang\.reflect|Class\.forName|getDeclaredField|getDeclaredMethod|setAccessible` (zero reflection)
- `isJeiLoaded` (JEI is required)
- Hardcoded string item lookups where typed mod constants exist
- `git status --short` confirms `CloudLib-Standalone` is completely untouched.
- If `Mod` was touched, confirm `INV-01` (zero `chance|probability|probabilistic` in `Mod/src/main/java/dev/vfyjxf/cirrus/api/planning` and `Mod/src/main/java/dev/vfyjxf/cirrus/planning/core`).

### 7.2 Build & Test Gate

1. **If any file under `Mod/` was edited**, run Spotless in its **own** Gradle invocation first:
   ```bash
   ./CalculatorCirrus/gradlew -p CalculatorCirrus :Mod:spotlessApply
   ```
2. **Run full compilation, tests, and packaging**:
   ```bash
   ./CalculatorCirrus/gradlew -p CalculatorCirrus \
     :Integration:test :Integration:jar \
     :Mod:compileTestmodJava :Mod:check :Mod:jar
   ```
3. **For rapid iteration while editing a single mod**, compile just its sourceSet:
   ```bash
   ./CalculatorCirrus/gradlew -p CalculatorCirrus :Integration:compile<Mod>Java
   ```

---

## 8. Common Pitfalls & Quick Fixes

| Symptom | Root Cause | Fix |
| :--- | :--- | :--- |
| `Failed to download default tool: accesstransformers-8.2.2.jar` | Missing Forge Maven for `net.minecraftforge` | Ensure `CalculatorCirrus/build.gradle` has `maven { url = "https://maven.minecraftforge.net/"; content { includeGroup "net.minecraftforge" } }` |
| `Entry META-INF/accesstransformer.cfg is a duplicate` | `sourceSets.main` manually re-added `resources.srcDir 'src/main/resources'` | Leave `sourceSets.main` empty (JavaPlugin already registers `src/main/java` and `src/main/resources`) |
| HTTP 522 from `repo.kenzie.mx` when adding CurseMaven dep | Gradle queried other repos before CurseMaven | Keep `curse.maven` inside `exclusiveContent` in `CalculatorCirrus/build.gradle` |
| `ParseDecision.handled(...)` compile error | Method name is `resolved` | Use `ParseDecision.resolved(projection)` / `ParseDecision.rejected(error)` / `ParseDecision.pass()` |
| `builder.gridInput(...)` compile error | Method name is `inputCell` | Use `builder.inputGrid(w, h)` + `builder.inputCell(col, row, content)` |
| `NoClassDefFoundError` at runtime when optional mod is absent | Target mod class imported in `@PluginMarker` class | Move all target-mod imports into the package-private `*Registrar` instantiated via `IntegrationFeature.of(meta, Registrar::new)` |
| Duplicate recipes shown in Cirrus UI | JEI category UID mismatch in `markMirrorDuplicate` | Inspect the mod's JEI category bytecode (`javap -p -c`) to verify the exact `ResourceLocation` path |
| Spotless fails on `Mod` after editing `SmithingRecipeSystem` | Fully-qualified name in code or Javadoc | Replace with normal import and run `:Mod:spotlessApply` in its own Gradle call before `:Mod:check` |
