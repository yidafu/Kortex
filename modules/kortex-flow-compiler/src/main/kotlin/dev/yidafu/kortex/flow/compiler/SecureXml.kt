package dev.yidafu.kortex.flow.compiler

import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilder
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 安全 DOM 解析工厂（§2.4 解析安全基线）：DOCTYPE 禁收（DTD / 外部实体禁用）+ secure processing。
 *
 * XSD 校验随待裁定②（converter 库 vs 自写）定案——本实现 = 子集结构校验（V1）承载等价检查面，
 * kortex 扩展元素不在 BPMN 2.0 XSD 词汇内，严格 XSD 校验与扩展面天然互斥（待裁定后如启用须
 * 以可扩展 XSD 承载）。
 */
internal object SecureXml {
    private const val FEATURE_DISALLOW_DOCTYPE = "http://apache.org/xml/features/disallow-doctype-decl"
    private const val FEATURE_EXTERNAL_GENERAL_ENTITIES = "http://xml.org/sax/features/external-general-entities"
    private const val FEATURE_EXTERNAL_PARAMETER_ENTITIES = "http://xml.org/sax/features/external-parameter-entities"

    fun newDocumentBuilder(): DocumentBuilder {
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = true
        factory.isXIncludeAware = false
        factory.isExpandEntityReferences = false
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
        factory.setFeature(FEATURE_DISALLOW_DOCTYPE, true)
        factory.setFeature(FEATURE_EXTERNAL_GENERAL_ENTITIES, false)
        factory.setFeature(FEATURE_EXTERNAL_PARAMETER_ENTITIES, false)
        return factory.newDocumentBuilder()
    }
}
