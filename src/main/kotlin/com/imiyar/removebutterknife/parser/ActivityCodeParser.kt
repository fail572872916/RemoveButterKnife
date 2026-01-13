package com.imiyar.removebutterknife.parser

import com.imiyar.removebutterknife.utils.getLayoutRes
import com.imiyar.removebutterknife.utils.underLineToHump
import com.imiyar.removebutterknife.utils.withViewBinding
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiJavaFile

class ActivityCodeParser(project: Project, private val vFile: VirtualFile, psiJavaFile: PsiJavaFile, private val psiClass: PsiClass) :
    BaseCodeParser(project, psiJavaFile, psiClass) {

    // [注意] 移除了 init 块，因为 execute() 方法现在控制所有流程

    override fun findViewInsertAnchor() {
        val onCreateMethod = psiClass.findMethodsByName("onCreate", false).firstOrNull() ?: return
        var isLayoutFoundInOnCreate = false

        // 1. 优先尝试：在 onCreate 中查找 setContentView(R.layout.xxx)
        onCreateMethod.body?.statements?.forEach { statement ->
            if (statement.text.trim().contains("R.layout.")) {
                isLayoutFoundInOnCreate = true
                val layoutRes = statement.text.trim().getLayoutRes()
                val bindingName = layoutRes.underLineToHump().withViewBinding()

                val afterStatement = elementFactory.createStatementFromText(
                    statement.text.toString().replace("R.layout.$layoutRes", "mBinding.getRoot()"), psiClass
                )
                val initStatement = elementFactory.createStatementFromText(
                    "mBinding = $bindingName.inflate(getLayoutInflater());", psiClass
                )

                addBindingField("private $bindingName mBinding;\n")
                addBindViewListStatement(onCreateMethod, statement)
                addMethodBeforeStatement(onCreateMethod, statement, initStatement)
                changeBindingStatement(onCreateMethod, statement, afterStatement)
                addImportStatement(vFile, layoutRes)
            }
        }

        // 2. 如果 onCreate 中没找到，尝试从 BaseActivity 继承的方法查找 (initLayout/getLayoutId)
        if (!isLayoutFoundInOnCreate) {
            val layoutRes = findLayoutResFromBaseMethods()
            if (layoutRes != null) {
                handleBaseActivityPattern(onCreateMethod, layoutRes)
            }
        }

        // 3. 遍历所有方法，将旧的 View 变量引用替换为 mBinding.xxx
        // 因为现在 deleteOldBindViewFields 是最后执行的，所以这里替换是安全的
        psiClass.methods.forEach {
            it.body?.statements?.forEach { statement ->
                changeBindViewStatement(statement)
            }
        }

        // 4. 处理内部类
        psiClass.innerClasses.forEach {
            it.methods.forEach { method ->
                method.body?.statements?.forEach { statement ->
                    changeBindViewStatement(statement)
                }
            }
        }
    }

    /**
     * 处理 BaseActivity 模式：在 onCreate 中找到 ButterKnife.bind 并插入 Binding 初始化代码
     */
    private fun handleBaseActivityPattern(onCreateMethod: com.intellij.psi.PsiMethod, layoutRes: String) {
        val bindingName = layoutRes.underLineToHump().withViewBinding()

        // 寻找 ButterKnife.bind(this) 作为插入锚点
        var bindStatement = onCreateMethod.body?.statements?.find {
            it.text.contains("ButterKnife.bind")
        }

        // 兜底逻辑：如果找不到 bind，尝试插在 onCreate 第一行（通常在 super 之后）
        if (bindStatement == null) {
            val statements = onCreateMethod.body?.statements
            if (statements != null && statements.isNotEmpty()) {
                bindStatement = statements[0]
            }
        }

        if (bindStatement != null) {
            // 生成 Binding 初始化代码
            val initText = "mBinding = $bindingName.inflate(getLayoutInflater());"
            // BaseActivity 模式下，最好重新 setContentView 以确保逻辑闭环
            val setContentViewText = "setContentView(mBinding.getRoot());"

            val initStatement = elementFactory.createStatementFromText(initText, psiClass)
            val contentStatement = elementFactory.createStatementFromText(setContentViewText, psiClass)

            // 1. 添加成员变量 private XxxBinding mBinding;
            addBindingField("private $bindingName mBinding;\n")

            // 2. 插入初始化代码
            onCreateMethod.body?.addBefore(initStatement, bindStatement)
            onCreateMethod.body?.addBefore(contentStatement, bindStatement)

            // 3. 处理 @BindViews 集合类型的注入
            addBindViewListStatement(onCreateMethod, bindStatement)

            // 4. 添加 Import
            addImportStatement(vFile, layoutRes)

            // 注意：ButterKnife.bind 的删除操作已移至 BaseCodeParser 的 deleteButterKnifeBindStatement 统一处理
        }
    }

    override fun findClickInsertAnchor() {
        val onCreateMethod = psiClass.findMethodsByName("onCreate", false).firstOrNull() ?: return
        insertOnClickMethod(onCreateMethod)
    }
}