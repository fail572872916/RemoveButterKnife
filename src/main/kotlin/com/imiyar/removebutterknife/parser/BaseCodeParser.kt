package com.imiyar.removebutterknife.parser

import com.google.gson.JsonParser
import com.imiyar.removebutterknife.utils.getAnnotationIds
import com.imiyar.removebutterknife.utils.getLayoutRes // [新增] 需要引入这个扩展方法
import com.imiyar.removebutterknife.utils.isOnlyContainsTarget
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

    val bindViewFieldLists = mutableListOf<Pair<String, String>>() // 使用@BindView的属性与单个字段
    private val bindViewListFieldLists = mutableListOf<Triple<String, String, MutableList<String>>>() // 使用@BindView的属性与多个字段
    private val onClickMethodLists = mutableListOf<Pair<String, String>>() // 使用@OnClick的属性与方法名
    private val onLongClickMethodLists = mutableListOf<Pair<String, String>>() // 使用@OnLongClick的属性与方法名
    private val onTouchMethodLists = mutableListOf<Pair<String, String>>() // 使用@OnTouch的属性与方法名
    protected val innerBindViewFieldLists = mutableListOf<Pair<String, String>>() // 需要使用fvb形式的类 -- @BindView的属性与单个字段

    val elementFactory = JavaPsiFacade.getInstance(project).elementFactory
    // 新增：保存待删除的PsiField对象，最后统一删除，防止PSI结构提前失效
    private val fieldsToDelete = mutableListOf<PsiField>()


    fun execute() {
        // 1. 先收集信息，不要急着删除字段，否则后续定位会乱
        collectBindViewAnnotation()
        findOnClickAnnotation()

        // 2. 插入代码、替换引用
        findViewInsertAnchor()
        findClickInsertAnchor()

        // 3. 清理工作：删除旧字段、删除ButterKnife引用
        deleteOldBindViewFields()
        deleteButterKnifeBindStatement()
    }

    // ... [findBindViewAnnotation 保持不变] ...
    fun findBindViewAnnotation(isDelete: Boolean = true) {
        psiClass.fields.forEach {
            it.annotations.forEach { psiAnnotation ->
                if (psiAnnotation.qualifiedName?.contains("BindView") == true) {
                    if ((psiAnnotation.findAttributeValue("value")?.text?.getAnnotationIds()?.size ?: 0) > 1) {
                        val first = it.name
                        val second = mutableListOf<String>()
                        psiAnnotation.findAttributeValue("value")?.text?.getAnnotationIds()?.forEach { id ->
                            second.add(id)
                        }
                        bindViewListFieldLists.add(Triple(it.type.toString(), first, second))
                        writeAction{
                            psiAnnotation.delete()
                        }
                    } else {
                        val first = it.name
                        val second = psiAnnotation.findAttributeValue("value")?.lastChild?.text.toString()
                        if (isDelete) {
                            bindViewFieldLists.add(Pair(first, second))
                        } else {
                            innerBindViewFieldLists.add(Pair(first, second))
                        }
                        writeAction {
                            if (isDelete) {
                                it.delete()
                            } else {
                                psiAnnotation.delete()
                            }
                        }
                    }
                }
            }
        }
    }

    // ... [findOnClickAnnotation 保持不变] ...
    fun findOnClickAnnotation() {
        psiClass.methods.forEach {
            it.annotations.forEach { psiAnnotation ->
                if (psiAnnotation.qualifiedName?.contains("OnClick") == true || psiAnnotation.qualifiedName?.contains("OnLongClick") == true || psiAnnotation.qualifiedName?.contains("OnTouch") == true) {
                    psiAnnotation.findAttributeValue("value")?.text?.getAnnotationIds()?.forEach { id ->
                        var second = "${it.name}("
                        it.parameterList.parameters.forEachIndexed { index, params ->
                            if (params.type.toString() == "PsiType:View") {
                                second += "view"
                            } else if (params.type.toString() == "PsiType:MotionEvent") {
                                second += "event"
                            }
                            if (index != it.parameterList.parameters.size - 1) {
                                second += ", "
                            }
                        }
                        second += ")"
                        if (psiAnnotation.qualifiedName?.contains("OnClick") == true) {
                            onClickMethodLists.add(Pair(id, second))
                        } else if (psiAnnotation.qualifiedName?.contains("OnLongClick") == true) {
                            onLongClickMethodLists.add(Pair(id, second))
                        } else if (psiAnnotation.qualifiedName?.contains("OnTouch") == true) {
                            onTouchMethodLists.add(Pair(id, second))
                        }
                    }

                    writeAction {
                        // 删除@OnClick注解
                        psiAnnotation.delete()
                    }
                }
            }
        }

    }
    /**
     * [修改] 仅收集 @BindView 信息，不执行删除操作
     */
    fun collectBindViewAnnotation() {
        psiClass.fields.forEach { field ->
            field.annotations.forEach { psiAnnotation ->
                if (psiAnnotation.qualifiedName?.contains("BindView") == true) {
                    // 标记该字段后续需要删除
                    fieldsToDelete.add(field)

                    if ((psiAnnotation.findAttributeValue("value")?.text?.getAnnotationIds()?.size ?: 0) > 1) {
                        // 处理 @BindViews({R.id.a, R.id.b})
                        val first = field.name
                        val second = mutableListOf<String>()
                        psiAnnotation.findAttributeValue("value")?.text?.getAnnotationIds()?.forEach { id ->
                            second.add(id)
                        }
                        bindViewListFieldLists.add(Triple(field.type.toString(), first, second))
                    } else {
                        // 处理 @BindView(R.id.xxx)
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
     * [新增] 统一删除之前标记的 @BindView 字段
     */
    private fun deleteOldBindViewFields() {
        writeAction {
            fieldsToDelete.forEach { field ->
                if (field.isValid) {
                    field.delete()
                }
            }
        }
    }
    // ... [addBindingField, changeBindingStatement 等中间方法保持不变] ...

    /**
     * 添加mBinding变量
     */
    protected fun addBindingField(fieldStr: String) {
        val lBrace = psiClass.lBrace
        if (lBrace != null) {
            writeAction {
                psiClass.addAfter(elementFactory.createFieldFromText(fieldStr, psiClass), lBrace)
            }
        } else {
            // 兜底：如果找不到大括号，尝试插在第一个字段前
            val firstField = psiClass.fields.firstOrNull()
            writeAction {
                if (firstField != null) {
                    psiClass.addBefore(elementFactory.createFieldFromText(fieldStr, psiClass), firstField)
                } else {
                    psiClass.add(elementFactory.createFieldFromText(fieldStr, psiClass))
                }
            }
        }
    }

    protected fun changeBindingStatement(method: PsiMethod, beforeStatement: PsiStatement, afterStatement: PsiStatement) {
        writeAction {
            method.addAfter(afterStatement, beforeStatement)
            beforeStatement.delete()
        }
    }

    protected fun addMethodAfterStatement(method: PsiMethod, statement: PsiStatement, newStatement: PsiStatement) {
        writeAction {
            method.addAfter(newStatement, statement)
        }
    }

    protected fun addMethodBeforeStatement(method: PsiMethod, statement: PsiStatement, newStatement: PsiStatement) {
        writeAction {
            method.addBefore(newStatement, statement)
        }
    }

    protected fun addImportStatement(vFile: VirtualFile, layoutRes: String) {
        val importList = psiJavaFile.importList
        val importStatement = elementFactory.createImportStatementOnDemand(getBindingJsonFile(vFile, layoutRes))
        writeAction {
            importList?.add(importStatement)
        }
    }

    protected fun addBindViewListStatement(psiMethod: PsiMethod, psiStatement: PsiStatement) {
        bindViewListFieldLists.forEachIndexed { index, triple ->
            writeAction {
                if (triple.first.contains("PsiType:List")) {
                    psiMethod.addAfter(elementFactory.createStatementFromText("${triple.second} = new ArrayList<>();\n", psiClass), psiStatement)
                } else {
                    psiMethod.addAfter(elementFactory.createStatementFromText("${triple.second} = new ${triple.first.substring(8, triple.first.length - 1)}${triple.third.size}];\n", psiClass), psiStatement)
                    println(triple.first.substring(8, triple.first.length - 1))
                }

                psiMethod.body?.statements?.forEach { statement ->
                    if (statement.text.trim() == "${triple.second} = new ArrayList<>();" || statement.text.trim() == "${triple.second} = new ${triple.first.substring(8, triple.first.length - 1)}${triple.third.size}];") {
                        triple.third.asReversed().forEachIndexed { index, name ->
                            if (triple.first.contains("PsiType:List")) {
                                psiClass.addAfter(elementFactory.createStatementFromText("${triple.second}.add(mBinding.${name.underLineToHump()});\n", psiClass), statement)
                            } else {
                                psiClass.addAfter(elementFactory.createStatementFromText("${triple.second}[${triple.third.size - 1 - index}] = mBinding.${name.underLineToHump()};\n", psiClass), statement)
                            }
                        }
                    }
                }
            }
        }
    }

    protected fun changeBindViewStatement(expression: PsiReferenceExpression) {
        val fieldName = expression.referenceName ?: return
        bindViewFieldLists.forEach { pair ->
            if (pair.first == fieldName) {
                val bindingFieldName = pair.second.underLineToHump()
                val newExpression = elementFactory.createExpressionFromText(
                    "mBinding.$bindingFieldName",
                    expression.context
                )
                writeAction {
                    expression.replace(newExpression)
                }
                return
            }
        }
        bindViewListFieldLists.forEach { triple ->
            if (triple.second == fieldName) {
                return
            }
        }
    }

    protected fun changeBindViewStatement(statement: PsiStatement) {
        var replaceText = statement.text.trim()
        var changed = false

        bindViewFieldLists.forEach { pair ->
            val regex = "\\b${pair.first}\\b".toRegex()
            if (regex.containsMatchIn(replaceText) &&
                !replaceText.contains("R.id.${pair.first}") &&
                !replaceText.contains("\"${pair.first}\"")) {

                replaceText = replaceText.replace(regex, "mBinding.${pair.second.underLineToHump()}")
                changed = true
            }
        }

        if (changed) {
            val replaceStatement = elementFactory.createStatementFromText(replaceText, psiClass)
            writeAction {
                statement.replace(replaceStatement)
            }
        }
    }

    // ========================================================================
    // [修改点] 插入initListener方法
    // 逻辑变更：优先检查方法是否存在。
    // 如果存在（BaseActivity子类常会override该方法），则直接追加代码，不创建新方法。
    // ========================================================================
    protected fun insertOnClickMethod(psiMethod: PsiMethod, isVB: Boolean = true, parameterName: String = "") {
        // 检查是否已经存在 initListener 方法
        val psiMethods = psiClass.findMethodsByName("initListener", false)

        if (psiMethods.isNotEmpty()) {
            // 情况1：方法已存在 (如 PlanMoneyActivity 中重写了 initListener)
            val listenerMethod = psiMethods[0]
            // 如果只有点击事件需要处理，我们直接追加到现有方法末尾
            if (onClickMethodLists.isNotEmpty() || onLongClickMethodLists.isNotEmpty() || onTouchMethodLists.isNotEmpty()) {
                writeAction {
                    if (isVB) {
                        insertOnClickStatementByVB(listenerMethod)
                    } else {
                        insertOnClickStatementByFVB(listenerMethod, parameterName)
                    }
                }
            }
        } else {
            // 情况2：方法不存在，创建并调用
            if (onClickMethodLists.isNotEmpty() || onLongClickMethodLists.isNotEmpty() || onTouchMethodLists.isNotEmpty()) {
                val createMethod = elementFactory.createMethodFromText("private void initListener() {}\n", psiClass)
                val psiStatement = elementFactory.createStatementFromText("initListener();", psiClass)
                writeAction {
                    psiMethod.addAfter(psiStatement, psiMethod.body?.statements?.last())
                    psiClass.addAfter(createMethod, psiMethod)

                    val listenerMethod = psiClass.findMethodsByName("initListener", false)[0]
                    if (isVB) {
                        insertOnClickStatementByVB(listenerMethod)
                    } else {
                        insertOnClickStatementByFVB(listenerMethod, parameterName)
                    }
                }
            }
        }
    }

    // ... [insertOnClickStatementByVB, insertOnClickStatementByFVB, insertInitViewMethod 等保持不变] ...

    private fun insertOnClickStatementByVB(psiMethod: PsiMethod) {
        onClickMethodLists.forEach { pair ->
            psiMethod.lastChild.add(elementFactory.createStatementFromText(getOnClickStatement(pair), psiClass))
        }
        onLongClickMethodLists.forEach { pair ->
            psiMethod.lastChild.add(elementFactory.createStatementFromText(getOnLongClickStatement(pair), psiClass))
        }
        onTouchMethodLists.forEach { pair ->
            psiMethod.lastChild.add(elementFactory.createStatementFromText(getOnTouchStatement(pair), psiClass))
        }
    }

    protected fun insertOnClickStatementByFVB(psiMethod: PsiMethod, parameterName: String) {
        onClickMethodLists.forEach { pair ->
            psiMethod.lastChild.add(elementFactory.createStatementFromText(getOnClickStatement(pair, parameterName), psiClass))
        }
        onLongClickMethodLists.forEach { pair ->
            psiMethod.lastChild.add(elementFactory.createStatementFromText(getOnLongClickStatement(pair, parameterName), psiClass))
        }
        onTouchMethodLists.forEach { pair ->
            psiMethod.lastChild.add(elementFactory.createStatementFromText(getOnTouchStatement(pair, parameterName), psiClass))
        }
    }

    protected fun insertInitViewMethod(psiMethod: PsiMethod, afterStatement: PsiStatement) {
        val psiMethods = psiClass.findMethodsByName("initView", false)
        if (psiMethods.isEmpty()) {
            val createMethod = elementFactory.createMethodFromText("private void initView() {}\n", psiClass)
            val psiStatement = elementFactory.createStatementFromText("initView();", psiClass)

            writeAction {
                psiMethod.addAfter(psiStatement, afterStatement)
                psiClass.addAfter(createMethod, psiMethod)

                val initViewMethod = psiClass.findMethodsByName("initView", false)[0]
                innerBindViewFieldLists.forEach { pair ->
                    initViewMethod.lastChild.add(elementFactory.createStatementFromText("${pair.first} = findViewById(R.id.${pair.second});", psiClass))
                }
            }
        }
    }

    private fun deleteButterKnifeBindStatement() {
        writeAction {
            psiJavaFile.importList?.importStatements?.forEach {
                if (it.qualifiedName?.lowercase()?.contains("butterknife") == true) {
                    it.delete()
                }
            }

            psiClass.methods.forEach {
                it.body?.statements?.forEach { statement ->
                    if (statement.text.trim().contains("ButterKnife.bind(")) {
                        statement.delete()
                    }
                }
            }

            val unBinderField = psiClass.fields.find {
                it.type.canonicalText.contains("Unbinder")
            }
            if (unBinderField != null) {
                psiClass.methods.forEach {
                    it.body?.statements?.forEach { statement ->
                        if (statement.firstChild.text.trim().contains(unBinderField.name)) {
                            statement.delete()
                        }
                    }
                }
                unBinderField.delete()
            }
        }
    }

    // ... [getOnClickStatement 等辅助方法保持不变] ...
    private fun getOnClickStatement(pair: Pair<String, String>, parameterName: String = ""): String {
        return if (parameterName.isNotEmpty()) {
            (if (parameterName == "null") "findViewById" else "$parameterName.findViewById") + "(R.id.${pair.first}).setOnClickListener(view -> ${pair.second});\n"
        } else {
            "mBinding.${pair.first.underLineToHump()}.setOnClickListener(view -> ${pair.second});\n"
        }
    }

    private fun getOnLongClickStatement(pair: Pair<String, String>, parameterName: String = ""): String {
        return if (parameterName.isNotEmpty()) {
            (if (parameterName == "null") "findViewById" else "$parameterName.findViewById") + "(R.id.${pair.first}).setOnLongClickListener(view -> {\n" +
                    "${pair.second};\n" +
                    "return false;\n" +
                    "});\n"
        } else {
            "mBinding.${pair.first.underLineToHump()}.setOnLongClickListener(view -> {\n" +
                    "${pair.second};\n" +
                    "return false;\n" +
                    "});\n"
        }
    }

    private fun getOnTouchStatement(pair: Pair<String, String>, parameterName: String = ""): String {
        return if (parameterName.isNotEmpty()) {
            (if (parameterName == "null") "findViewById" else "$parameterName.findViewById") + "(R.id.${pair.first}).setOnTouchListener((view, event) -> {\n" +
                    "${pair.second};\n" +
                    "return false;\n" +
                    "});\n"
        } else {
            "mBinding.${pair.first.underLineToHump()}.setOnTouchListener((view, event) -> {\n" +
                    "${pair.second};\n" +
                    "return false;\n" +
                    "});\n"
        }
    }

    // ... [getBindingJsonFile, readJsonFile, writeAction 保持不变] ...

    private fun getBindingJsonFile(vFile: VirtualFile, layoutRes: String): String {
        val listFilesName = mutableListOf<String>()
        var fileName = vFile.parent
        while (!fileName.toString().endsWith("src")) {
            fileName = fileName.parent
        }

        var bindImportClass = ""
        var moduleFile = File("${fileName.parent.path}/build/intermediates/data_binding_base_class_log_artifact/debug/out/")
        if (moduleFile.isDirectory) {
            if (moduleFile.listFiles() != null && moduleFile.listFiles().isNotEmpty()) {
                moduleFile = moduleFile.listFiles()[0]
            }
        }
        if (moduleFile.isFile) {
            val jsonObject = JsonParser.parseString(readJsonFile(moduleFile)).asJsonObject
            if (jsonObject.get("mappings").asJsonObject.get(layoutRes) != null) {
                bindImportClass = jsonObject.get("mappings").asJsonObject.get(layoutRes).asJsonObject.get("module_package").asString
            }
        }

        if (bindImportClass.isNotEmpty()) {
            return bindImportClass
        } else {
            val dataBindingDir = "${fileName.parent.parent.path}${File.separator}"
            val file = File(dataBindingDir)
            if (file.isDirectory) {
                file.listFiles()?.forEach {
                    if (it.isDirectory && !it.isHidden) {
                        listFilesName.add(it.absolutePath)
                    }
                }
            }

            listFilesName.forEach {
                val fileStr = "$it/build/intermediates/data_binding_base_class_log_artifact/debug/out/"
                var jsonFile = File(fileStr)
                if (jsonFile.isDirectory) {
                    if (jsonFile.listFiles() != null && jsonFile.listFiles().isNotEmpty()) {
                        jsonFile = jsonFile.listFiles()[0]
                    }
                }
                if (jsonFile.isFile) {
                    val jsonObject = JsonParser.parseString(readJsonFile(jsonFile)).asJsonObject
                    if (jsonObject.get("mappings").asJsonObject.get(layoutRes) != null) {
                        bindImportClass = jsonObject.get("mappings").asJsonObject.get(layoutRes).asJsonObject.get("module_package").asString
                    }
                }
                if (bindImportClass.isNotEmpty()) {
                    return@forEach
                }
            }
        }

        return bindImportClass
    }

    private fun readJsonFile(jsonFile: File): String {
        val sb = StringBuffer()
        BufferedReader(InputStreamReader(FileInputStream(jsonFile), "UTF-16BE")).useLines { lines ->
            lines.forEach {
                sb.append(it)
            }
        }
        return sb.toString()
    }


    private fun writeAction(commandName: String = "RemoveButterKnifeWriteAction", runnable: Runnable) {
        WriteCommandAction.runWriteCommandAction(project, commandName, "RemoveButterKnifeGroupID", runnable, psiJavaFile)
    }

    // ========================================================================
    // [新增] 供 ActivityCodeParser 等子类调用，用于从 initLayout/getLayoutId 中提取布局ID
    // ========================================================================
    protected fun findLayoutResFromBaseMethods(): String? {
        // 常见的 BaseActivity 定义布局的方法名
        val targetMethods = listOf("initLayout", "getLayoutId", "getLayoutResId")

        for (methodName in targetMethods) {
            val method = psiClass.findMethodsByName(methodName, false).firstOrNull()
            if (method != null) {
                val body = method.body ?: continue
                for (statement in body.statements) {
                    // 查找 return 语句且包含 R.layout
                    if (statement is PsiReturnStatement && statement.text.contains("R.layout.")) {
                        return statement.text.trim().getLayoutRes()
                    }
                }
            }
        }
        return null
    }



    open fun findViewInsertAnchor() {}

    open fun findClickInsertAnchor() {}

}