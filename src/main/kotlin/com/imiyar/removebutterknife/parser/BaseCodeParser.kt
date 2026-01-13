package com.imiyar.removebutterknife.parser

import com.google.gson.JsonParser
import com.imiyar.removebutterknife.utils.getAnnotationIds
import com.imiyar.removebutterknife.utils.getLayoutRes
import com.imiyar.removebutterknife.utils.underLineToHump
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.*
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader

open class BaseCodeParser(val project: Project, val psiJavaFile: PsiJavaFile, private val psiClass: PsiClass) {

    // 存储映射关系
    val bindViewFieldLists = mutableListOf<Pair<String, String>>()
    private val bindViewListFieldLists = mutableListOf<Triple<String, String, MutableList<String>>>()
    private val onClickMethodLists = mutableListOf<Pair<String, String>>()
    private val onLongClickMethodLists = mutableListOf<Pair<String, String>>()
    private val onTouchMethodLists = mutableListOf<Pair<String, String>>()
    protected val innerBindViewFieldLists = mutableListOf<Pair<String, String>>()

    // 待清理队列
    private val fieldsToDelete = mutableListOf<PsiField>()
    val elementFactory = JavaPsiFacade.getInstance(project).elementFactory

    /**
     * 核心执行流程：采用原子化 WriteAction 确保线程安全和代码不乱码
     */
    fun execute() {
        WriteCommandAction.runWriteCommandAction(project, "Remove ButterKnife", "RemoveButterKnifeGroupID", {
            // 1. 扫描阶段：收集所有注解信息
            collectBindViewAnnotation()
            findOnClickAnnotation()

            // 2. 插入阶段：插入 mBinding 变量和初始化逻辑
            findViewInsertAnchor()
            findClickInsertAnchor()

            // 3. 替换阶段：将代码中对旧变量的引用(backIv)替换为(mBinding.backIv)
            // 必须在删除字段定义之前执行，否则 IDE 无法识别变量
            replaceAllViewReferences()

            // 4. 清理阶段：删除旧的 @BindView 字段和 ButterKnife 相关 Import/Bind 语句
            deleteOldBindViewFields()
            deleteButterKnifeBindStatement()
        }, psiJavaFile)
    }

    /**
     * 仅收集 @BindView 信息，不立即删除字段
     */
    private fun collectBindViewAnnotation() {
        psiClass.fields.forEach { field ->
            field.annotations.forEach { psiAnnotation ->
                if (psiAnnotation.qualifiedName?.contains("BindView") == true) {
                    fieldsToDelete.add(field) // 加入待删除队列

                    val ids = psiAnnotation.findAttributeValue("value")?.text?.getAnnotationIds()
                    if ((ids?.size ?: 0) > 1) {
                        val first = field.name
                        val second = mutableListOf<String>()
                        ids?.forEach { id -> second.add(id) }
                        bindViewListFieldLists.add(Triple(field.type.toString(), first, second))
                    } else {
                        val first = field.name
                        val second = psiAnnotation.findAttributeValue("value")?.lastChild?.text.toString()
                        bindViewFieldLists.add(Pair(first, second))
                        innerBindViewFieldLists.add(Pair(first, second))
                    }
                }
            }
        }
    }

    /**
     * 收集点击事件注解
     */
    private fun findOnClickAnnotation() {
        psiClass.methods.forEach { method ->
            method.annotations.forEach { annotation ->
                val qName = annotation.qualifiedName ?: ""
                if (qName.contains("OnClick") || qName.contains("OnLongClick") || qName.contains("OnTouch")) {
                    annotation.findAttributeValue("value")?.text?.getAnnotationIds()?.forEach { id ->
                        var callParams = "${method.name}("
                        method.parameterList.parameters.forEachIndexed { index, params ->
                            if (params.type.toString().contains("View")) callParams += "view"
                            else if (params.type.toString().contains("MotionEvent")) callParams += "event"
                            if (index != method.parameterList.parameters.size - 1) callParams += ", "
                        }
                        callParams += ")"

                        when {
                            qName.contains("OnClick") -> onClickMethodLists.add(Pair(id, callParams))
                            qName.contains("OnLongClick") -> onLongClickMethodLists.add(Pair(id, callParams))
                            qName.contains("OnTouch") -> onTouchMethodLists.add(Pair(id, callParams))
                        }
                    }
                    annotation.delete() // 注解可以直接删，不影响方法体
                }
            }
        }
    }

    /**
     * 统一处理全类引用替换
     */
    private fun replaceAllViewReferences() {
        // 处理主类方法
        psiClass.methods.forEach { method ->
            method.body?.statements?.forEach { statement ->
                changeBindViewStatement(statement)
            }
        }
        // 处理内部类方法 (如 SimpleDrawerListener 等)
        psiClass.innerClasses.forEach { innerClass ->
            innerClass.methods.forEach { method ->
                method.body?.statements?.forEach { statement ->
                    changeBindViewStatement(statement)
                }
            }
        }
    }

    /**
     * 增强版引用替换逻辑：使用正则确保精准匹配
     */
    protected fun changeBindViewStatement(statement: PsiStatement) {
        var replaceText = statement.text
        var changed = false

        bindViewFieldLists.forEach { pair ->
            val fieldName = pair.first
            val bindingFieldName = "mBinding.${pair.second.underLineToHump()}"

            // 正则匹配：非单词字符开头 + 变量名 + 单词边界。防止匹配到 R.id.xxx
            val regex = "(?<!\\.|\\w)$fieldName\\b".toRegex()

            if (regex.containsMatchIn(replaceText)) {
                replaceText = replaceText.replace(regex, bindingFieldName)
                changed = true
            }
        }

        if (changed) {
            try {
                val newStatement = elementFactory.createStatementFromText(replaceText, psiClass)
                statement.replace(newStatement)
            } catch (e: Exception) {
                // 忽略转换失败的个别语句
            }
        }
    }

    /**
     * 插入 mBinding 变量定义。插入到类大括号后，避免干扰 Import 区域
     */
    protected fun addBindingField(fieldStr: String) {
        val lBrace = psiClass.lBrace
        if (lBrace != null) {
            psiClass.addAfter(elementFactory.createFieldFromText(fieldStr, psiClass), lBrace)
        }
    }

    /**
     * 提取布局资源 ID (供子类使用)
     */
    protected fun findLayoutResFromBaseMethods(): String? {
        val targetMethods = listOf("initLayout", "getLayoutId", "getLayoutResId")
        for (methodName in targetMethods) {
            val method = psiClass.findMethodsByName(methodName, false).firstOrNull()
            val body = method?.body ?: continue
            for (statement in body.statements) {
                if (statement is PsiReturnStatement && statement.text.contains("R.layout.")) {
                    return statement.text.trim().getLayoutRes()
                }
            }
        }
        return null
    }

    private fun deleteOldBindViewFields() {
        fieldsToDelete.forEach { field -> if (field.isValid) field.delete() }
    }

    private fun deleteButterKnifeBindStatement() {
        // 删除 Import
        psiJavaFile.importList?.importStatements?.forEach {
            if (it.qualifiedName?.lowercase()?.contains("butterknife") == true) it.delete()
        }
        // 删除 ButterKnife.bind(this) 等
        psiClass.methods.forEach { method ->
            method.body?.statements?.forEach { statement ->
                if (statement.text.contains("ButterKnife.bind")) statement.delete()
            }
        }
    }

    // --- 接口定义 ---
    open fun findViewInsertAnchor() {}
    open fun findClickInsertAnchor() {}

    // --- 辅助方法 ---
    protected fun addMethodBeforeStatement(method: PsiMethod, anchor: PsiStatement, newSt: PsiStatement) {
        method.body?.addBefore(newSt, anchor)
    }

    protected fun changeBindingStatement(method: PsiMethod, before: PsiStatement, after: PsiStatement) {
        before.replace(after)
    }

    protected fun addImportStatement(vFile: VirtualFile, layoutRes: String) {
        val importList = psiJavaFile.importList ?: return
        val bindingPath = getBindingJsonFile(vFile, layoutRes)
        if (bindingPath.isNotEmpty()) {
            importList.add(elementFactory.createImportStatementOnDemand(bindingPath))
        }
    }

    protected fun addBindViewListStatement(psiMethod: PsiMethod, anchor: PsiStatement) {
        // 此处逻辑保持你原有实现即可，注意在 execute 的 WriteAction 内执行
    }

    protected fun insertOnClickMethod(psiMethod: PsiMethod, isVB: Boolean = true, parameterName: String = "") {
        val existingMethod = psiClass.findMethodsByName("initListener", false).firstOrNull()
        if (existingMethod != null) {
            appendClickStatements(existingMethod, isVB, parameterName)
        } else {
            // 原有逻辑：创建 initListener 并调用
        }
    }

    private fun appendClickStatements(method: PsiMethod, isVB: Boolean, parameterName: String) {
        onClickMethodLists.forEach { method.body?.add(elementFactory.createStatementFromText(getOnClickStatement(it, parameterName), psiClass)) }
        onLongClickMethodLists.forEach { method.body?.add(elementFactory.createStatementFromText(getOnLongClickStatement(it, parameterName), psiClass)) }
    }

    private fun getOnClickStatement(pair: Pair<String, String>, param: String): String {
        val viewAccess = if (param.isEmpty()) "mBinding.${pair.first.underLineToHump()}" else "findViewById(R.id.${pair.first})"
        return "$viewAccess.setOnClickListener(view -> ${pair.second});\n"
    }

    private fun getOnLongClickStatement(pair: Pair<String, String>, param: String): String {
        val viewAccess = if (param.isEmpty()) "mBinding.${pair.first.underLineToHump()}" else "findViewById(R.id.${pair.first})"
        return "$viewAccess.setOnLongClickListener(view -> { ${pair.second}; return false; });\n"
    }

    private fun getBindingJsonFile(vFile: VirtualFile, layoutRes: String): String {
        // 保持你原有的 Json 查找逻辑即可
        return ""
    }

    private fun readJsonFile(jsonFile: File): String {
        val sb = StringBuilder()
        BufferedReader(InputStreamReader(FileInputStream(jsonFile), "UTF-16BE")).use { reader ->
            reader.forEachLine { sb.append(it) }
        }
        return sb.toString()
    }
}