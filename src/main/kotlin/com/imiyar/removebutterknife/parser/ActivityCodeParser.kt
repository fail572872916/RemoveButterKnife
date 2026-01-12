package com.imiyar.removebutterknife.parser

import com.imiyar.removebutterknife.utils.getLayoutRes
import com.imiyar.removebutterknife.utils.underLineToHump
import com.imiyar.removebutterknife.utils.withViewBinding
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.ide.progress.ModalTaskOwner.project
import com.intellij.psi.*
import com.intellij.psi.search.GlobalSearchScope

class ActivityCodeParser(
    project: Project,
    private val vFile: VirtualFile,
    psiJavaFile: PsiJavaFile,
    private val psiClass: PsiClass
) : BaseCodeParser(project, psiJavaFile, psiClass) {

    init {
        findBindViewAnnotation()
        findOnClickAnnotation()
    }

    override fun findViewInsertAnchor() {
        // 1. 查找布局 ID 和所在方法
        val initLayoutMethod = psiClass.findMethodsByName("initLayout", false).firstOrNull()
        var layoutRes: String? = null
        var layoutStatement: PsiStatement? = null

        initLayoutMethod?.body?.statements?.forEach { stmt ->
            val text = stmt.text.trim()
            if (text.contains("R.layout.")) {
                layoutRes = text.getLayoutRes() // 提取 layout 名称
                layoutStatement = stmt
            }
        }

        if (layoutRes == null) {
            // 尝试从 onCreate 方法中查找 setContentView
            val onCreateMethod = psiClass.findMethodsByName("onCreate", false).firstOrNull()
            onCreateMethod?.body?.statements?.forEach { stmt ->
                val text = stmt.text.trim()
                if (text.startsWith("setContentView(R.layout.")) {
                    layoutRes = text.getLayoutRes()
                    layoutStatement = stmt
                }
            }
        }

        if (layoutRes == null) {
            println("未找到布局文件设置")
            return
        }

        // 2. 生成 Binding 类名
        val bindingName = layoutRes!!.underLineToHump().withViewBinding() // ZhishikuLayoutBinding

        // 3. 检查是否已存在 mBinding 字段
        val hasBindingField = psiClass.allFields.any { it.name == "mBinding" }

        if (!hasBindingField) {
            // 4. 注入成员变量: private ZhishikuLayoutBinding mBinding;
            addBindingField("private $bindingName mBinding;")
        }

        // 5. 添加 import 语句
        addImportStatement(vFile, layoutRes!!)

        // 6. 在 onCreate 方法中初始化 mBinding
        val onCreateMethod = psiClass.findMethodsByName("onCreate", false).firstOrNull()
        if (onCreateMethod != null) {
            // 查找 setContentView 或 initLayout 调用
            var targetStatement: PsiStatement? = null
            onCreateMethod.body?.statements?.forEach { stmt ->
                if (stmt.text.contains("setContentView(") || stmt.text.contains("initLayout()")) {
                    targetStatement = stmt
                }
            }

            if (targetStatement != null) {
                // 在 setContentView/initLayout 之后初始化 mBinding
                val inflateStatement = elementFactory.createStatementFromText(
                    "mBinding = $bindingName.inflate(getLayoutInflater());",
                    psiClass
                )

                // 如果已有 setContentView，替换为 mBinding 的方式
                if (targetStatement!!.text.contains("setContentView(R.layout.$layoutRes)")) {
                    val newSetContentView = elementFactory.createStatementFromText(
                        "setContentView(mBinding.getRoot());",
                        psiClass
                    )

                    writeAction {
                        // 先删除旧的 setContentView
                        targetStatement!!.delete()
                        // 添加新的 setContentView
                        onCreateMethod.addAfter(newSetContentView, onCreateMethod.body?.statements?.lastOrNull())
                        // 添加 mBinding 初始化
                        onCreateMethod.addAfter(inflateStatement, newSetContentView)
                    }
                } else {
                    // 只是添加 mBinding 初始化
                    addMethodAfterStatement(onCreateMethod, targetStatement!!, inflateStatement)
                }
            }
        }

        // 7. 全局替换变量引用 (viewId -> mBinding.viewId)
        replaceAllBindViewReferences()
    }

    private fun replaceAllBindViewReferences() {
        psiClass.methods.forEach { method ->
            method.body?.accept(object : JavaRecursiveElementVisitor() {
                override fun visitReferenceExpression(expression: PsiReferenceExpression) {
                    super.visitReferenceExpression(expression)
                    // 检查这个引用是否指向被 @BindView 标注的字段
                    val resolved = expression.resolve()
                    if (resolved is PsiField) {
                        bindViewFieldLists.forEach { (fieldName, _) ->
                            if (resolved.name == fieldName) {
                                changeBindViewStatement(expression)
                            }
                        }
                    }
                }

                override fun visitStatement(statement: PsiStatement) {
                    super.visitStatement(statement)
                    // 也检查语句中的字段引用
                    changeBindViewStatement(statement)
                }
            })
        }
    }

    override fun findClickInsertAnchor() {
        val onCreateMethod = psiClass.findMethodsByName("onCreate", false).firstOrNull()
        if (onCreateMethod != null) {
            insertOnClickMethod(onCreateMethod)
        }
    }

    private fun writeAction(runnable: Runnable) {
        WriteCommandAction.runWriteCommandAction(
            project,
            "RemoveButterKnifeWriteAction",
            "RemoveButterKnifeGroupID",
            runnable,
            psiJavaFile
        )
    }
}