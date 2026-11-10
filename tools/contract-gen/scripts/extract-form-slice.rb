# frozen_string_literal: true
# Kortex2 契约切片工具（P1.1 扩提取，R8 单文件聚合口径）：从原仓 Kortex openapi 提取本仓三域契约——
#   design.yaml   ← 原仓 design.yaml /forms*、/form-widgets*、/dict-types*、/wo-types 顶级 CRUD
#                   + 原仓 extension.yaml 元数据聚合面（/dicts*、/form-meta、/wo-types/tree、
#                   /wo-types/{parentCode}/children、/wo-types/{typeCode}/form——R10 裁 /process 反查）
#   dispatch.yaml ← 原仓 dispatch.yaml D1 批 15 path（rules 8 / dispatchers 1 / decisions 4 /
#                   sandbox dry-run 1 / redispatch 1，分派域 §2.7 分批裁剪口径）+ geo 族 7 path
#                   （GRID 网格派单并入批次携带）；POST /dispatch/resolve 为 Kortex2 新增
#                   （§7-4 已裁定），不在本工具范围——切片后手工增补
#   common.yaml   ← 被引用组件闭包 ∪ 平台标准组件白名单
# runtime.yaml 为 Kortex2 原生运行态面（R11 /form-data 族），不在本工具范围（手写维护）。
# 用法：ORIGIN_OPENAPI=/path/to/Kortex/openapi bash tools/contract-gen/scripts/extract-form-slice.sh
# 提取后须人工审阅 diff、跑 pnpm contract:gen + ./gradlew openApiGenerate 双侧验证，
# 并随提交重钉 contract-baseline tag（提取含真实契约内容的变更对基线是全量替换）。
require "yaml"
require "set"

src_dir, out_dir = ARGV

# 每源：文件 + 路径选择器（前缀集 − 排除集）；选择口径随批次裁定演进，逐条可对账
SOURCES = {
  design: {
    file: "design.yaml",
    prefixes: %w[/forms /form-widgets /dict-types /wo-types],
    excludes: [],
  },
  ext: {
    file: "extension.yaml",
    prefixes: ["/dicts", "/form-meta", "/wo-types/tree", "/wo-types/{parentCode}", "/wo-types/{typeCode}/form"],
    excludes: [],
  },
  dispatch: {
    file: "dispatch.yaml",
    prefixes: [
      "/dispatch-rules", "/dispatch-dispatchers", "/dispatch-decisions",
      "/dispatch-sandbox/dry-run", "/dispatch/redispatch",
      "/region-lists", "/geo-regions", "/region-org-mappings",
    ],
    excludes: [
      # rules 8 path = /dispatch-rules、/{id}、/{id}/publish、/{id}/disable、/{id}/enable、
      # /{id}/copy、/{id}/versions、/binding-check（CRUD 共用路径，全保留——§2.7 口径）
      "/dispatch-sandbox/dry-run-binding",      # 沙箱另两入口随消费批
      "/dispatch-decisions/consistency-report", # AI 对比面板消费批
    ],
  },
}.freeze

# 输出文件 ← 参与合并的源（同组源的本文件 schema 闭包合并进同一 components.schemas）
OUT_GROUPS = {
  "design.yaml" => %i[design ext],
  "dispatch.yaml" => %i[dispatch],
}.freeze

# 平台标准组件白名单：无论切片是否引用一律保留（runtime.yaml 手写面与后续契约增补的
# 公共依赖底座；与原仓 common.yaml 同源同名）
PLATFORM_STANDARD = %w[
  IdempotencyKey PageParam SizeParam
  ErrorEnvelope FieldIssue
  Conflict Forbidden NotFound ServerError Unauthorized ValidationError
].freeze

REF_RE = %r{\A((?:\./common\.yaml)?)#/components/(schemas|parameters|responses)/([^/\s#]+)}

docs = SOURCES.each_with_object({}) { |(src, cfg), h| h[src] = YAML.load_file(File.join(src_dir, cfg[:file]), aliases: true) }
common = YAML.load_file(File.join(src_dir, "common.yaml"), aliases: true)

common_used = Hash.new { |h, k| h[k] = Set.new }
seen_common = Set.new
local_schemas = Hash.new { |h, k| h[k] = Set.new } # source => Set<schema 名>
schema_nodes = {}                                  # [source, 名] => schema 节点
queue = []

# scope = source | :common——各源本文件引用解析到各自 components（跨源重名最终合并时对账），
# 外部 ./common.yaml 引用统一入 common_used 闭包
def collect_refs(node, source, queue, local_schemas, common_used)
  case node
  when Hash
    node.each_value do |v|
      if v.is_a?(String) && (m = REF_RE.match(v))
        kind, name = m[2], m[3]
        if m[1] == "./common.yaml" || source == :common
          # 外部 common 引用，或 common 组件内部互引——统一入 common 闭包
          common_used[kind] << name
          queue << [:common, kind, name]
        elsif kind == "schemas"
          next if local_schemas[source].include?(name)

          local_schemas[source] << name
          queue << [:schema, source, name]
        else
          common_used[kind] << name
          queue << [:common, kind, name]
        end
      elsif v.is_a?(Hash) || v.is_a?(Array)
        collect_refs(v, source, queue, local_schemas, common_used)
      end
    end
  when Array
    node.each { |v| collect_refs(v, source, queue, local_schemas, common_used) }
  end
end

selected_paths = SOURCES.each_with_object({}) do |(src, cfg), h|
  h[src] = docs[src]["paths"].select do |p, _|
    next false if cfg[:excludes].include?(p)

    cfg[:prefixes].any? { |pre| p.start_with?(pre) }
  end
end

selected_paths.each { |src, paths| collect_refs(paths, src, queue, local_schemas, common_used) }

until queue.empty?
  scope, a, b = queue.shift
  if scope == :schema
    source, name = a, b
    node = docs[source].dig("components", "schemas", name)
    raise "missing #{source} schema #{name}" if node.nil?

    schema_nodes[[source, name]] = node
    collect_refs(node, source, queue, local_schemas, common_used)
  else
    kind, name = a, b
    key = "#{kind}/#{name}"
    next if seen_common.include?(key)

    seen_common << key
    node = common.dig("components", kind, name)
    raise "missing common #{kind} #{name}" if node.nil?

    collect_refs(node, :common, queue, local_schemas, common_used)
  end
end

# 组内源 schema 合并（跨源重名且内容不一致即拒——避免静默覆盖语义）
merged = OUT_GROUPS.each_with_object({}) do |(out_file, sources), h|
  schemas = {}
  sources.each do |source|
    local_schemas[source].sort.each do |name|
      node = schema_nodes[[source, name]]
      raise "schema 名跨源冲突：#{name}（#{source}）" if schemas.key?(name) && schemas[name] != node

      schemas[name] = node
    end
  end
  h[out_file] = schemas
end

# Float 字段扫描（YAML.dump 精度失真预警，承原脚本口径）
floats = []
scan = lambda do |node, path|
  case node
  when Hash then node.each { |k, v| scan.call(v, "#{path}/#{k}") }
  when Array then node.each_with_index { |v, i| scan.call(v, "#{path}/#{i}") }
  when Float then floats << path
  end
end

Dir.mkdir(out_dir) unless Dir.exist?(out_dir)
header = "# Kortex2 契约（spec-first，前后端唯一接口来源）。\n"
header += "# 本文件由原仓 Kortex openapi 机械切片提取（schema $ref 闭包完整，口径见脚本头注），\n"
header += "# 字段语义注释随域落码逐步回填；改接口先改本文件再生成（AGENTS.md 契约优先）；破坏性变更过 oasdiff 门禁。\n"

OUT_GROUPS.each do |out_file, sources|
  paths = {}
  sources.each { |src| paths.merge!(selected_paths[src]) }
  scan.call(paths, "paths")
  doc = {
    "openapi" => "3.1.0",
    "info" => { "title" => "Kortex2 #{out_file == 'dispatch.yaml' ? '分派域' : '设计域'} API（原仓切片）", "version" => "0.1.0" },
    "paths" => paths,
    "components" => { "schemas" => merged[out_file] },
  }
  File.write(File.join(out_dir, out_file), header + YAML.dump(doc))
  puts "#{out_file}: #{paths.size} paths, #{merged[out_file].size} schemas (sources: #{sources.join('+')})"
end

common_components = %w[schemas parameters responses].filter_map do |kind|
  names = common_used[kind] | Set.new(PLATFORM_STANDARD)
  picked = common.dig("components", kind).to_h.select { |k, _| names.include?(k) }
  next if picked.empty?

  [kind, picked]
end.to_h
common_doc = {
  "openapi" => "3.1.0",
  "info" => { "title" => "Kortex2 共享契约组件（切片 + 平台标准白名单）", "version" => "0.1.0" },
  "paths" => {},
  "components" => common_components,
}
File.write(File.join(out_dir, "common.yaml"), header + YAML.dump(common_doc))
puts "common.yaml: #{common_components.values.sum(&:size)} components"

puts "float warnings: #{floats.inspect}"
