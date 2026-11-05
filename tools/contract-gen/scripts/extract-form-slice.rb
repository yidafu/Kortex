# frozen_string_literal: true
# Kortex2 脚手架：从原仓 openapi/design.yaml 提取表单子系统契约切片（/forms*、/form-widgets*
# 路径 + schema $ref 闭包；common.yaml 同步裁剪为被引用组件集）。
# 用法：ruby /tmp/kortex2_extract.rb <原仓openapi目录> <Kortex2 openapi输出目录>
require "yaml"
require "set"

src_dir, out_dir = ARGV
design = YAML.load_file(File.join(src_dir, "design.yaml"), aliases: true)
common = YAML.load_file(File.join(src_dir, "common.yaml"), aliases: true)

REF_RE = %r{\A((?:\./common\.yaml)?)#/components/(schemas|parameters|responses)/([^/\s#]+)}

local_schemas = Set.new
common_used = Hash.new { |h, k| h[k] = Set.new }
seen_common = Set.new
queue = []

# scope = :design | :common——common 组件内部引用解析到 common 自身（ErrorEnvelope/FieldIssue）
def collect_refs(node, scope, queue, local_schemas, common_used)
  case node
  when Hash
    node.each_value do |v|
      if v.is_a?(String) && (m = REF_RE.match(v))
        external = m[1] == "./common.yaml"
        kind, name = m[2], m[3]
        if external || scope == :common
          common_used[kind] << name
          queue << [:common, kind, name]
        elsif kind == "schemas"
          queue << [:design_schema, name, name] unless local_schemas.include?(name)
          local_schemas << name
        else
          common_used[kind] << name
          queue << [:common, kind, name]
        end
      elsif v.is_a?(Hash) || v.is_a?(Array)
        collect_refs(v, scope, queue, local_schemas, common_used)
      end
    end
  when Array
    node.each { |v| collect_refs(v, scope, queue, local_schemas, common_used) }
  end
end

paths = design["paths"].select { |p, _| p.start_with?("/forms") || p.start_with?("/form-widgets") }
collect_refs(paths, :design, queue, local_schemas, common_used)

until queue.empty?
  scope, a, b = queue.shift
  if scope == :design_schema
    node = design.dig("components", "schemas", a)
    raise "missing design schema #{a}" if node.nil?
    collect_refs(node, :design, queue, local_schemas, common_used)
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

floats = []
scan = lambda do |node, path|
  case node
  when Hash then node.each { |k, v| scan.call(v, "#{path}/#{k}") }
  when Array then node.each_with_index { |v, i| scan.call(v, "#{path}/#{i}") }
  when Float then floats << path
  end
end
scan.call(paths, "paths")

design_out = {
  "openapi" => design["openapi"].to_s,
  "info" => { "title" => "Kortex2 设计域 API（表单子系统切片）", "version" => "0.1.0" },
  "paths" => paths,
  "components" => { "schemas" => design["components"]["schemas"].select { |k, _| local_schemas.include?(k) } },
}

common_out = {
  "openapi" => "3.1.0",
  "info" => { "title" => "Kortex2 共享契约组件（表单子系统切片）", "version" => "0.1.0" },
  "paths" => {},
  "components" => %w[schemas parameters responses].filter_map do |kind|
    next if common_used[kind].empty?
    [kind, common["components"][kind].select { |k, _| common_used[kind].include?(k) }]
  end.to_h,
}

Dir.mkdir(out_dir) unless Dir.exist?(out_dir)
header = "# Kortex2 契约（spec-first，前后端唯一接口来源）。\n"
header += "# 本文件由原仓 Kortex openapi/design.yaml 表单切片机械提取（schema $ref 闭包完整），\n"
header += "# 字段语义注释随表单子系统落码逐步回填；改接口先改本文件再生成（AGENTS.md 契约优先）。\n"
File.write(File.join(out_dir, "design.yaml"), header + YAML.dump(design_out))
File.write(File.join(out_dir, "common.yaml"), header + YAML.dump(common_out))

puts "form paths: #{paths.keys.size}"
puts "local schemas: #{local_schemas.size} -> #{local_schemas.to_a.sort.join(', ')}"
puts "common used: #{common_used.map { |k, v| "#{k}:#{v.to_a.sort.join('/')}" }.join(' | ')}"
puts "float warnings: #{floats.inspect}"
