package dev.frontconsole.launcher

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

class UpdateProvider : FileProvider()

@Suppress("DEPRECATION")
private fun validatePackage(context: Context, apk: File, offer: UpdateOffer) {
    val pm = context.packageManager
    val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES
        else PackageManager.GET_SIGNATURES
    fun PackageInfo.signer() = if (Build.VERSION.SDK_INT >= 28) signingInfo?.apkContentsSigners?.singleOrNull()
        else signatures?.singleOrNull()
    val installed = pm.getPackageInfo(context.packageName, flags)
    val target = pm.getPackageArchiveInfo(apk.path, flags)
    val installedSigner = installed.signer()
    if (target == null || target.packageName != context.packageName || target.versionName != offer.version ||
        target.versionCode != offer.versionCode || !offer.newerThan(BuildConfig.RELEASE_BUILD, installed.versionCode))
        throw UpdateFailure("이 기기에 맞는 Front PORTAL 설치 파일이 아니에요.")
    if (installedSigner == null || installedSigner != target.signer())
        throw UpdateFailure("현재 앱과 서명이 달라요. 앱을 삭제하지 말고 기존 설치본의 서명 전환 안내를 확인해 주세요.")
}

internal data class UpdateState(
    val configured: Boolean,
    val busy: Boolean = false,
    val progress: Int? = null,
    val checked: Boolean = false,
    val offer: UpdateOffer? = null,
    val installer: File? = null,
    val error: String? = null
)

internal class AppUpdates(private val context: Application, private val scope: CoroutineScope) {
    private val credential = DeviceSecret(context, "update-token.bin", "frontportal.update.github")
    private val model = MutableStateFlow(UpdateState(credential.exists))
    val state = model.asStateFlow()
    private val apk = File(context.cacheDir, "updates/Front-PORTAL.apk")
    private var nextCheck = 0L

    init {
        // A previous update may have replaced this process after launching the installer.
        if (apk.exists()) apk.delete()
    }

    fun checkIfDue() {
        if (model.value.configured && !model.value.busy && model.value.installer == null &&
            SystemClock.elapsedRealtime() >= nextCheck) check()
    }

    private fun readToken(): String = credential.read() ?: throw UpdateFailure("GitHub 토큰을 등록해 주세요.")

    // Exceptions from networking may include signed URLs. Only publish controlled messages.
    private fun runUpdate(start: UpdateState, task: () -> UpdateState) {
        if (model.value.busy) return
        model.value = start.copy(busy = true, error = null, installer = null)
        scope.launch {
            try {
                model.value = withContext(Dispatchers.IO) { task() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = when (e) {
                    is UpdateFailure -> e.explanation
                    is IOException -> "네트워크 연결과 기기의 저장 공간을 확인해 주세요."
                    else -> "업데이트를 확인하지 못했어요. 토큰과 릴리스를 확인해 주세요."
                }
                model.value = start.copy(busy = false, progress = null, error = message)
            }
        }
    }

    fun check(newToken: String? = null) {
        nextCheck = SystemClock.elapsedRealtime() + 6 * 60 * 60_000L
        runUpdate(UpdateState(model.value.configured)) {
            val token = newToken?.trim() ?: readToken()
            if (token.length !in 12..255 || !token.all { it.isLetterOrDigit() || it == '_' || it == '-' })
                throw UpdateFailure("토큰을 한 줄로 입력해 주세요.")
            val offer = GitHubUpdates(token).check()
            if (newToken != null) credential.save(token)
            UpdateState(true, checked = true, offer = offer)
        }
    }

    fun clear() = runUpdate(model.value) {
        credential.clear()
        apk.delete()
        UpdateState(false)
    }

    fun download() {
        val offer = model.value.offer ?: return
        val start = UpdateState(true, checked = true, offer = offer, progress = 0)
        runUpdate(start) {
            apk.parentFile?.mkdirs()
            try {
                GitHubUpdates(readToken()).download(offer, apk) { percent ->
                    model.value = model.value.copy(progress = percent)
                }
                validatePackage(context, apk, offer)
                start.copy(progress = null, installer = apk)
            } catch (e: Exception) {
                apk.delete()
                throw e
            }
        }
    }

    fun installIntent(file: File): Intent {
        require(file == apk && file == model.value.installer)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
        model.value = model.value.copy(installer = null)
        return Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    fun installationError(message: String) {
        model.value = model.value.copy(installer = null, error = message)
    }
}
