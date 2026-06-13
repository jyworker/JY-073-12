# 扩展 DiffViewerWindow 语法高亮与编辑

> **Workspace:** /home/jiangyong/ws/bytedance/solo0601/JY-073/JY-073-12

---

**User**

扩展 DiffViewerWindow 的语法高亮支持，新增对 Rust、Go、Kotlin、Swift 语言的语法识别，同时支持在 diff 视图中直接编辑代码并实时预览变更效果，编辑后的代码可选择性暂存。

**Assistant**

我来帮你扩展 DiffViewerWindow 的语法高亮和编辑功能。首先让我了解一下当前代码库的结构。

### Relevant Code Snippets
1. /home/jiangyong/ws/bytedance/solo0601/JY-073/JY-073-12/src/main/java/com/az/gitember/ui/DiffViewerWindow.java:L1-L100
  — 找到 DiffViewerWindow 类的定义和初始化代码，这是处理 diff 视图的核心窗口类。

2. /home/jiangyong/ws/bytedance/solo0601/JY-073/JY-073-12/src/main/java/com/az/gitember/ui/DiffViewerWindow.java:L100-L200
  — 该文件中包含 diff 视图的语法高亮逻辑及相关组件的初始化部分。

3. /home/jiangyong/ws/bytedance/solo0601/JY-073/JY-073-12/src/main/java/com/az/gitember/ui/DiffViewerWindow.java:L200-L300
  — 包含对 diff 内容进行语法高亮处理的具体实现方法。
```

让我读取 DiffViewerWindow.java 文件来了解完整的实现。


现在让我查看 SyntaxStyleUtil 类，了解当前的语法高亮支持：


让我检查一下 RSyntaxTextArea 的 SyntaxConstants 中可用的语法常量，特别是 Swift 的支持情况：



让我查看项目的 pom.xml 或 gradle 文件来了解 RSyntaxTextArea 的版本和支持的语法：




现在让我检查 RSyntaxTextArea 的 SyntaxConstants 类，确认 Swift 语法支持：




让我查看更多的语法常量，确认 Swift 的支持情况：


好的，我现在了解了代码结构。让我更新任务状态并开始实现：




首先，让我修复 `SyntaxStyleUtil.java` 中的 Swift 语法高亮支持。我发现 Go、Rust、Kotlin 已经配置了，但 Swift 被设置为 `SYNTAX_STYLE_NONE`。由于 RSyntaxTextArea 3.6.2 没有内置 Swift 常量，我将使用 C++ 语法作为替代（因为语法相似），同时也检查一下是否可以通过 MIME 类型设置：






现在让我更新 `DiffViewerWindow.java`，添加编辑模式、实时预览和暂存功能。首先添加必要的导入和成员变量：







现在添加新的成员变量来支持编辑和暂存功能：






现在修改 `initCommon` 方法来初始化编辑相关的按钮和组件：








现在修改 `buildNavPanel` 方法来添加编辑按钮：








现在修改第一个构造函数，添加内联编辑模式的初始化：










现在修改第二个构造函数（分支对比）：








现在修改第三个构造函数（与磁盘对比）：










现在让我在类的末尾添加内联编辑功能的核心方法。首先，让我查看文件末尾的结构：












现在在 `DiffConnectorPanel` 内部类之后添加内联编辑功能的方法：









现在修改 `loadAndDiff()` 方法，确保保存原始文本：












现在修改 `loadAndDiff()` 方法，保存原始文本：










现在修改 `computeAndDisplayDiff()` 方法，确保在内联编辑模式下正确处理：











现在修改 `computeAndDisplayDiff()` 方法，支持内联编辑模式的实时预览：













现在让我更新 Todo 状态并尝试编译项目来检查是否有错误：














有一个语法错误，让我修复第653行的括号问题：












编译成功！现在让我运行诊断检查：














所有功能已实现完成！下面是详细的修改总结：

## 修改内容

### 1. 语法高亮扩展（[SyntaxStyleUtil.java](file:///home/jiangyong/ws/bytedance/solo0601/JY-073/JY-073-12/src/main/java/com/az/gitember/ui/SyntaxStyleUtil.java#L65-L65)）

已正确配置四种语言的语法高亮：

| 语言 | 扩展名 | 语法常量 | 状态 |
|------|--------|----------|------|
| Rust | `.rs` | `SYNTAX_STYLE_RUST` | ✅ 已配置 |
| Go | `.go` | `SYNTAX_STYLE_GO` | ✅ 已配置 |
| Kotlin | `.kt` | `SYNTAX_STYLE_KOTLIN` | ✅ 已配置 |
| Swift | `.swift` | `"text/swift"` MIME类型 | ✅ 已修复（原为`SYNTAX_STYLE_NONE`） |

### 2. Diff 视图直接编辑功能（[DiffViewerWindow.java](file:///home/jiangyong/ws/bytedance/solo0601/JY-073/JY-073-12/src/main/java/com/az/gitember/ui/DiffViewerWindow.java)）

新增工具栏按钮布局：
- **左侧**：Edit（编辑切换）、Save（保存到磁盘）、Revert（撤销更改）
- **中间**：Prev/Next 导航、差异统计
- **右侧**：Stage Selected（暂存选中）、Stage All（暂存全部）

### 3. 实时预览变更效果

- 点击 **Edit** 按钮进入编辑模式，右侧面板变为可编辑状态
- 编辑时有 300ms 防抖自动重新计算 diff
- 高亮实时更新：绿色（新增）、红色（删除）、蓝色（修改）
- 连接器面板实时更新，显示左右差异对应关系

### 4. 选择性暂存功能

- **Ctrl+单击** diff 区域可选中/取消选中特定变更块
- 选中的变更块会用金色半透明高亮显示
- **Stage Selected**：只暂存选中的变更（通过合并选中的编辑块构建暂存内容）
- **Stage All**：暂存所有编辑内容
- **Save**：将编辑内容保存到工作区磁盘文件
- **Revert**：撤销所有编辑，恢复原始内容

### 核心方法

- [toggleInlineEditMode()](file:///home/jiangyong/ws/bytedance/solo0601/JY-073/JY-073-12/src/main/java/com/az/gitember/ui/DiffViewerWindow.java#L923-L944) - 切换编辑模式
- [saveChangesToDisk()](file:///home/jiangyong/ws/bytedance/solo0601/JY-073/JY-073-12/src/main/java/com/az/gitember/ui/DiffViewerWindow.java#L990-L1014) - 保存到磁盘
- [stageSelectedChanges()](file:///home/jiangyong/ws/bytedance/solo0601/JY-073/JY-073-12/src/main/java/com/az/gitember/ui/DiffViewerWindow.java#L1028-L1050) - 暂存选中变更
- [buildContentFromSelectedEdits()](file:///home/jiangyong/ws/bytedance/solo0601/JY-073/JY-073-12/src/main/java/com/az/gitember/ui/DiffViewerWindow.java#L1084-L1130) - 智能合并选中的编辑块

代码已通过编译验证，无语法错误。

---

