package io.github.noodles_studio.revisiongraph.platform

import com.intellij.openapi.project.Project
import git4idea.config.GitExecutableManager
import io.github.noodles_studio.revisiongraph.git.ProcessGitCommandRunner

internal fun ideaGitCommandRunner(project: Project) = ProcessGitCommandRunner {
    GitExecutableManager.getInstance().getPathToGit(project)
}
