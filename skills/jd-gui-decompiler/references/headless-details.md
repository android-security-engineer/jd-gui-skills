# 无头模式详解

主 SKILL 给了四工具的速查；本文档补充返回结构、检索语义、Android 支持、错误处理的细节。无头模式是主线用法，无需任何图形环境。

---

## 五工具参数与返回

### inspect
- 参数：`file`
- 返回 JSON：`container_type`、`class_count`、`file_count`、`total_uncompressed_bytes`、`top_level_packages`（按 4 层深度聚合的顶层包，如 `org/apache/kafka/clients`）、`note`（下一步提示）。
- 用途：摸底。打开未知容器时先 inspect（秒回，不全量反编译），看类型/类数/包结构再决定用 list_classes 还是 search。

### list_classes
- 参数：`file`（jar/war/ear/zip/目录/class/apk/dex）
- 返回 JSON：`classes`（干净 `.class` 路径列表，**可直接作为 `decompile_file` 的 `entry`**）、`entries`（`{path,dir,size}`）、`class_count`、`entry_count`。
- 路径无前导空格，原样回传——不要手动编辑路径。

### decompile_file
- 参数：`file`、`entry?`（省略则反编译首个顶层类）
- 返回：源码文本本身（每行带 `/* NN */` 行号前缀）。

### search_in_sources
- 参数：`file`、`query`、`case_sensitive?`(默认false)、`entry_filter?`、`max_results?`(默认200)
- 返回 JSON：`matches[{path,line,text}]`、`files`（命中文件列表）、`file_hit_count`、`match_count`、`truncated`、`case_sensitive`、`entry_filter`、`scanned_class_count`、`query`。
- `entry_filter`：路径前缀过滤，限定只反编译扫描匹配前缀的类。如 `org/apache/kafka/clients/producer/`（一个包）或 `com/example/Foo.class`（单个类）。大 jar 用它可把扫描类数从数千降到几十，大幅提速且降噪。空=全量。
- `scanned_class_count`：实际被反编译扫描的类数（用 entry_filter 后应远小于总类数），便于 AI 判断成本。
- `truncated=true` 表示实际命中超过 `max_results`（只返回了前 N 条），但 `file_hit_count`/`files` 仍是全量统计。
- 返回的 `text` 已剥掉 `/* NN */` 行号前缀；匹配时也忽略该前缀。

### save_all_sources
- 参数：`file`、`output_dir`
- 返回 JSON：`written`（写入文件路径列表）、`written_count`。等价 GUI 的 "Save All Sources"。

## 标准工作流

```
list_classes(file)                              → 拿 classes，挑目标
decompile_file(file, entry=<classes里的路径>)    → 读单个类源码
  或 search_in_sources(file, query)             → 跨全部类定位关键字（行号+文本）
  或 save_all_sources(file, output_dir)         → 批量导出 .java
```

**关键约束**：`decompile_file` 的 `entry` 必须来自 `list_classes` 的 `classes`（不猜路径、不带前导空格）。

## 返回结构约定

- 正常结果在 `result.content[0].text`。
- `list_classes`/`search_in_sources`/`save_all_sources` 的 text 是 **JSON 字符串**，需二次 parse。
- `decompile_file` 的 text 就是源码本身。
- **工具级错误返回 `result.isError=true` 的文本内容**（不是 JSON-RPC 协议错误 `-32603`），AI 能读到提示并纠正。

## Android APK/DEX 支持

JD-GUI/JD-Core 本身只认 JVM 字节码。无头层内置 **dex2jar**（`com.googlecode.d2j`，随 fat jar 打包），打开 `.apk`/`.dex` 时先把 Dalvik 字节码翻译成临时 `.class` jar（多 dex 感知），再交给 JD-Core，对四个工具**完全透明**——直接传 apk 路径即可。

转换结果按文件指纹（路径+大小+mtime）缓存，重复调用不重复翻译。

> 坑：git-lfs 占位符 apk（文件头是 `<!DOCTYPE` 不是 `PK`/`504b`）不是有效包，会优雅返回 `isError`。真机测试前先筛 `head -c2 == 504b`（即 `PK`）。

## 错误分支（均 isError:true，带可操作提示）

| 触发 | 提示 |
|------|------|
| 文件不存在 | `File does not exist: ...` |
| entry 路径错 | `Entry not found: '...'. Use list_classes to get exact entry paths` |
| query 为空 | `query must not be empty` |
| 无效 apk/dex | `No Dalvik classes found in ... (not a valid APK/DEX, or it contains no classes.dex)` |
| 不支持的容器 | `Unsupported / unreadable container (expected jar/war/ear/apk/dex/zip/dir/class)` |

## 已验证的规模

- services-1.6.6.jar：335 类（list/decompile/search/save 全通）
- kafka-clients-3.6.1.jar：2356 类（同上，含行级搜索大小写敏感、1426 文件导出）
- OWASP UnCrackable-Level1.apk：dex2jar 转换后 7 类（含 AES/ECB/PKCS7Padding 真实源码）
- 三类错误分支均 isError:true，stderr 全程干净。
