# 评论 AI 模型仓库 `bil_models.json` 约定规范

Bilibili Innocent Lab 的评论分类器采用**薄加载器（Thin Loader）**设计：主模块与 `.bilp` 运行时插件均不硬编码模型跑分或介绍文案。各受支持模型仓库可通过在默认分支根目录放置一份 `bil_models.json` 文件，向模型管理页及单个模型详情卡提供统一的评测指标与简介；若某仓库未放置该文件，客户端将自动忽略，仅展示从 GitHub Releases 读取的基础信息，不影响发现、下载或运行模型。

## 1. 托管路径

模块打开「下载与管理 AI 评论模型」页时，会自动从以下地址拉取（按需走 `gh-proxy.com` 镜像兜底）：

```
https://raw.githubusercontent.com/<owner>/<repo>/HEAD/bil_models.json
```

当前受支持仓库：
- `LiJiaHua1024/OjinjinNet`
- `jichuo1/MeguvizCAC`

## 2. 正向单调指标约定

为了让普通用户一眼横向对比，所有进度条与数值均遵循**越大越好 / 越长越好（正向单调）**：
- **拦截率（`catchRatePct`）**：对应 Recall 百分比（`0`–`100`），越大越好。
- **防误杀（`falsePositivePct` + 自动反向条 / `bars.safe`）**：传入真实误杀率百分比（如 `0.8` 表示 `0.80%`），客户端自动将更低的误杀率映射为更长的「防误杀」进度条，也可通过 `bars.safe`（`0`–`100`）显式指定条长。
- **推理速度（`mflops` + 本机实测优先）**：
  - 未下载前统一采用与测试机硬件完全无关的 **64-token 单条计算量 `mflops`**（越小越快，客户端自动对数反向映射为正向速度条与轻/快/中/慢档位），避免不同开发者高配/低配电脑实测数字不可比。
  - 模型下载到手机后，客户端支持**在本机实测 20 条混合长度中文评论**，自动以当前手机真实的 `条/秒` 与单条 `ms` 覆盖展示与进度条；若仓库仅提供了 `throughputPerSec` / `latencyMs`，客户端也自动向后兼容。

## 3. JSON Schema 示例

`models` 键名支持以下三种任一写法（按精确匹配优先）：
1. 规范化模型 ID（例如 `ojinjinnet_v1_5_0_nano`、`meguvizcac_v0_3_0_loop_2x4_e192`）
2. 兼容旧版别名（例如 `ojinjin_nano`、`cac_v03_2x4_e192`）
3. Release 中的 `.zip` 文件名（例如 `ojinjinnet-nano-int8-v1.5.0.zip`）

```json
{
  "schemaVersion": 1,
  "benchmarkNote": "OjinjinBench-v3 Hard（端到端）",
  "models": {
    "ojinjinnet_v1_5_0_nano": {
      "title": "OjinjinNet v1.5.0 极速版 (Nano)",
      "shortDescription": "体积最小速度最快，日常评论区已够用，或作级联初筛。",
      "catchRatePct": 90.7,
      "falsePositivePct": 0.57,
      "mflops": 12.2
    }
  }
}
```

### 字段说明

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `title` | String | 否 | 覆盖默认标题，简洁展示型号定位 |
| `shortDescription` | String | 否 | 详情卡展示的一句话简介 |
| `catchRatePct` | Number | 否 | 拦截率（Recall，0–100） |
| `falsePositivePct` | Number | 否 | 误杀率（FPR，0–100，如 `0.41` 表示 `0.41%`） |
| `mflops` | Number | 否 | **推荐** 64-token 推理计算量（MFLOPs，硬件无关，越小越快） |
| `throughputPerSec` / `latencyMs` | Number | 否 | 可选兼容字段（无 `mflops` 时退化使用；本机实测后会被本机数据覆盖） |
| `bars.catch` / `safe` / `speed` | Int (0–100) | 否 | 可选显式覆盖三条展示进度百分比；省略时由上述数值单调换算 |
| `benchmarkNote` | String | 否 | 简短一行评测集名称（如 `OjinjinBench-v3 Hard（端到端）`） |
