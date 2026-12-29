package io.github.rufid

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.OpenableColumns
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.AdapterView
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import io.github.rufid.core.BlockDeviceBackup
import io.github.rufid.core.BootMediaInspector
import io.github.rufid.core.ByteFormatter
import io.github.rufid.core.CancellationToken
import io.github.rufid.core.CapacityProbe
import io.github.rufid.core.CacheBackedWimSplitStrategy
import io.github.rufid.core.ImageClassifier
import io.github.rufid.core.ImageKind
import io.github.rufid.core.WindowsMediaIso
import io.github.rufid.core.WindowsInstallerRequirement
import io.github.rufid.core.IsoWriteMode
import io.github.rufid.core.LastErrorReport
import io.github.rufid.core.OperationCancelledException
import io.github.rufid.core.Progress
import io.github.rufid.core.RawImageWriter
import io.github.rufid.core.ReadBenchmark
import io.github.rufid.core.ReinitializeConfirmation
import io.github.rufid.core.SeekableBlockDevice
import io.github.rufid.core.WritePlan
import io.github.rufid.core.VerificationKind
import io.github.rufid.download.ChecksumManifestParser
import io.github.rufid.download.DirectDownloadWriter
import io.github.rufid.download.HtmlLandingPageException
import io.github.rufid.download.OfficialImage
import io.github.rufid.download.OfficialImageCatalog
import io.github.rufid.archive.ArchiveKind
import io.github.rufid.archive.ArchivePlan
import io.github.rufid.archive.ZipArchiveExtractor
import io.github.rufid.archive.SevenZipArchiveExtractor
import io.github.rufid.format.ExFatVolumeBuilder
import io.github.rufid.format.Fat32VolumeBuilder
import io.github.rufid.format.RecoveryVolumeLabel
import io.github.rufid.format.UsbRecoveryFormatter
import io.github.rufid.format.UsbRecoveryPlan
import io.github.rufid.format.UsbRecoveryPlanner
import io.github.rufid.fs.WinPeFat32Verifier
import io.github.rufid.payload.PayloadCatalog
import io.github.rufid.ntfs.NtfsNativeTools
import io.github.rufid.ntfs.RealNtfsProcessLauncher
import io.github.rufid.ntfs.SparseNtfsImageBuilder
import io.github.rufid.ntfs.WindowsInstallBackendMode
import io.github.rufid.ntfs.WindowsIsoBackendWriter
import io.github.rufid.partition.BootPayloadKind
import io.github.rufid.partition.FileSystemType
import io.github.rufid.partition.MbrTable
import io.github.rufid.partition.PartitionPlan
import io.github.rufid.partition.PartitionTableType
import io.github.rufid.partition.UefiArchitecture
import io.github.rufid.partition.UefiNtfsPartitionTableMode
import io.github.rufid.partition.UefiNtfsRuntimeWriter
import io.github.rufid.partition.UefiNtfsSecureBootVerifier
import io.github.rufid.storage.AndroidUriImageSource
import io.github.rufid.storage.SafTreeArchiveSink
import io.github.rufid.usb.UsbDeviceOpener
import io.github.gplaider.libusboid.ReadbackPath
import io.github.gplaider.libusboid.ReadSizePath
import io.github.gplaider.libusboid.compareReadSizes
import io.github.gplaider.libusboid.android.UsbDeviceOpener as UsbEngine
import io.github.rufid.usb.UsbMassStorageDevice
import io.github.rufid.usb.UsbScsiBlockDevice
import io.github.rufid.usb.UsbTarget
import io.github.rufid.usb.target
import io.github.rufid.usb.selectTarget
import io.github.rufid.ui.BrowseAndRecoverController
import io.github.rufid.ui.FormatAndTestController
import io.github.rufid.ui.HealthAndRescueController
import io.github.rufid.ui.RufidButtonRow
import io.github.rufid.ui.RufidHostCallbacks
import io.github.rufid.ui.RufidPalette
import io.github.rufid.ui.RufidTab
import io.github.rufid.windows.WindowsCustomizationOptions
import io.github.rufid.windows.WindowsIsoPlan
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

private data class UiPalette(
    val isDark: Boolean,
    val background: Int,
    val surface: Int,
    val surfaceAlt: Int,
    val field: Int,
    val text: Int,
    val muted: Int,
    val stroke: Int,
    val primary: Int,
    val primarySoft: Int,
    val danger: Int,
    val dangerSoft: Int,
    val success: Int,
    val onAccent: Int,
)

private fun Context.uiPalette(): UiPalette {
    val nightMode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
    return if (nightMode == Configuration.UI_MODE_NIGHT_YES) {
        UiPalette(
            isDark = true,
            background = Color.rgb(13, 18, 19),
            surface = Color.rgb(22, 29, 30),
            surfaceAlt = Color.rgb(30, 39, 41),
            field = Color.rgb(16, 23, 24),
            text = Color.rgb(235, 241, 240),
            muted = Color.rgb(159, 173, 174),
            stroke = Color.rgb(48, 60, 62),
            primary = Color.rgb(72, 203, 188),
            primarySoft = Color.rgb(18, 55, 52),
            danger = Color.rgb(255, 136, 111),
            dangerSoft = Color.rgb(65, 34, 29),
            success = Color.rgb(101, 214, 144),
            onAccent = Color.rgb(7, 26, 27),
        )
    } else {
        UiPalette(
            isDark = false,
            background = Color.rgb(247, 249, 249),
            surface = Color.rgb(255, 255, 255),
            surfaceAlt = Color.rgb(239, 245, 245),
            field = Color.rgb(255, 255, 255),
            text = Color.rgb(29, 35, 36),
            muted = Color.rgb(91, 105, 108),
            stroke = Color.rgb(216, 224, 224),
            primary = Color.rgb(0, 109, 119),
            primarySoft = Color.rgb(229, 246, 245),
            danger = Color.rgb(174, 64, 49),
            dangerSoft = Color.rgb(252, 235, 232),
            success = Color.rgb(45, 106, 79),
            onAccent = Color.WHITE,
        )
    }
}

private enum class BootMode {
    Image,
    Url,
    FreeDos,
}

private data class PendingBackup(
    val request: BackupRequest,
    val device: UsbMassStorageDevice,
)

private data class PendingIsoConfirmation(
    val identity: BackupIdentity,
    val capacityBytes: Long,
    val exportBytes: Long,
)

private data class PreparedWriteState(
    val selectedImage: AndroidUriImageSource?,
    val url: String,
    val checksum: String,
    val bootMode: BootMode,
    val imageWriteMode: IsoWriteMode,
    val windowsCustomizations: WindowsCustomizationOptions,
    val autoVerifyAfterWrite: Boolean,
    val activeTab: RufidTab,
    val rawOption: Int?,
    val statusMessage: String?,
    val progressPercent: Int,
)

private sealed interface IoResult<out T> {
    data class Success<T>(val value: T) : IoResult<T>
    data object Cancelled : IoResult<Nothing>
    data class Failure(val error: Throwable) : IoResult<Nothing>
}

@SuppressLint("SetTextI18n")
class MainActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var usbManager: UsbManager
    private lateinit var ui: UiPalette

    private var selectedImage: AndroidUriImageSource? = null
    private var pendingBackup: PendingBackup? = null
    private var pendingIsoConfirmation: PendingIsoConfirmation? = null
    private var explicitTarget: UsbTarget? = null
    @Volatile
    private var usbGeneration = 0
    private lateinit var rawOptions: LinearLayout
    private var rawPicker: android.widget.Spinner? = null
    private val peakBytes: Int get() = when (rawPicker?.selectedItemPosition) {
        1, 4, 6 -> 262144
        2, 3, 5 -> 1048576
        7 -> 4194304
        else -> 0
    }
    private val extendedReadback: Boolean get() = (rawPicker?.selectedItemPosition ?: 0) in 3..7
    private val largeWriteBatch: Boolean get() = (rawPicker?.selectedItemPosition ?: 0) in 5..7
    private var autoVerifyAfterWrite: Boolean = true
    private var windowsCustomizations: WindowsCustomizationOptions = WindowsCustomizationOptions()
    private var activeTab: RufidTab = RufidTab.Write
    private var pendingExportTreeCallback: ((Uri) -> Unit)? = null
    private var pendingActivityRequest: Int? = null
    private var openDialogCount = 0
    private var lastLocaleTag: String = ""
    private var pendingLocaleRefresh = false
    private var localeRefreshPosted = false
    private var restoredUrl: String = ""
    private var restoredChecksum: String = ""
    private var devices: List<UsbMassStorageDevice> = emptyList()
    @Volatile
    private var selectedDevice: UsbMassStorageDevice? = null
    private var bootMode: BootMode = BootMode.Image
    private var imageWriteMode: IsoWriteMode = IsoWriteMode.RawImage
    @Volatile
    private var currentOperation: CancellationToken? = null
    private var activityStarted = false

    private lateinit var languageButton: Button
    private lateinit var tabWriteButton: Button
    private lateinit var cancelButton: Button
    private lateinit var tabFormatButton: Button
    private lateinit var tabHealthButton: Button
    private lateinit var tabRecoverButton: Button
    private lateinit var writeTabContainer: LinearLayout
    private lateinit var formatTabView: View
    private lateinit var healthTabView: View
    private lateinit var recoverTabView: View
    private lateinit var windowsOptionsContainer: LinearLayout
    private lateinit var formatController: FormatAndTestController
    private lateinit var healthController: HealthAndRescueController
    private lateinit var recoverController: BrowseAndRecoverController

    private lateinit var mainScroll: ScrollView
    private lateinit var statusText: TextView
    private lateinit var imageText: TextView
    private lateinit var deviceText: TextView
    private lateinit var bootModeText: TextView
    private lateinit var urlInput: EditText
    private lateinit var checksumInput: EditText
    private lateinit var urlRow: View
    private lateinit var checksumRow: View
    private lateinit var officialIsoRow: View
    private lateinit var imageModeButton: Button
    private lateinit var urlModeButton: Button
    private lateinit var freeDosModeButton: Button
    private lateinit var rawWriteModeButton: Button
    private lateinit var windowsFat32ModeButton: Button
    private lateinit var windowsNtfsMbrModeButton: Button
    private lateinit var windowsNtfsGptModeButton: Button
    private lateinit var winPeFat32ModeButton: Button
    private lateinit var imageWriteModeText: TextView
    private lateinit var progressBar: ProgressBar

    private val usbPermissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_USB_PERMISSION -> {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    if (granted) {
                        setStatus(getString(R.string.main_usb_permission_granted))
                        refreshDevices()
                    } else {
                        setStatus(getString(R.string.main_usb_permission_denied))
                    }
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED,
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    usbGeneration++
                    explicitTarget = null
                    rawPicker?.setSelection(0)
                    refreshDevices()
                }
            }
        }
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguages.wrapContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val restored = lastNonConfigurationInstance as? PreparedWriteState
        restorePreparedState(restored)
        lastLocaleTag = localeTag(resources.configuration)
        ui = uiPalette()
        styleSystemBars()
        usbManager = getSystemService(USB_SERVICE) as UsbManager
        registerUsbReceiver()
        setContentView(buildUi())
        refreshDevices()
        if (restored != null) {
            applyRestoredUi(restored)
            if (restored.statusMessage != null) statusText.text = restored.statusMessage
            progressBar.progress = restored.progressPercent.coerceIn(0, 100)
        }
    }

    override fun onStart() {
        super.onStart()
        activityStarted = true
        presentPendingIsoConfirmation()
        scheduleLocaleRefreshIfIdle()
    }

    override fun onStop() {
        activityStarted = false
        super.onStop()
    }

    override fun onDestroy() {
        currentOperation?.cancel()
        pendingBackup = null
        pendingIsoConfirmation = null
        pendingExportTreeCallback = null
        pendingActivityRequest = null
        runCatching { unregisterReceiver(usbPermissionReceiver) }
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val tag = localeTag(newConfig)
        if (tag == lastLocaleTag) return
        lastLocaleTag = tag
        pendingLocaleRefresh = true
        scheduleLocaleRefreshIfIdle()
    }

    @Suppress("DEPRECATION")
    override fun onRetainNonConfigurationInstance(): Any? {
        val rawOption = if (Build.VERSION.SDK_INT >= 28) {
            rawPicker?.let { picker ->
                picker.selectedItemPosition.takeIf { it in 0..7 }
            }
        } else {
            null
        }
        return PreparedWriteState(
            selectedImage = selectedImage,
            url = if (::urlInput.isInitialized) urlInput.text?.toString().orEmpty() else restoredUrl,
            checksum = if (::checksumInput.isInitialized) {
                checksumInput.text?.toString().orEmpty()
            } else {
                restoredChecksum
            },
            bootMode = bootMode,
            imageWriteMode = imageWriteMode,
            windowsCustomizations = windowsCustomizations,
            autoVerifyAfterWrite = autoVerifyAfterWrite,
            activeTab = activeTab,
            rawOption = rawOption,
            statusMessage = if (::statusText.isInitialized) statusText.text?.toString() else null,
            progressPercent = if (::progressBar.isInitialized) progressBar.progress else 0,
        )
    }

    private fun restorePreparedState(state: PreparedWriteState?) {
        if (state == null) return
        selectedImage = state.selectedImage
        bootMode = state.bootMode
        imageWriteMode = state.imageWriteMode
        windowsCustomizations = state.windowsCustomizations
        autoVerifyAfterWrite = state.autoVerifyAfterWrite
        activeTab = state.activeTab
        restoredUrl = state.url
        restoredChecksum = state.checksum
    }

    private fun applyRestoredUi(state: PreparedWriteState) {
        switchTab(state.activeTab)
        val rawOption = state.rawOption
        if (rawOption != null) {
            rawPicker?.let { picker ->
                if (rawOption in 0 until picker.count) {
                    picker.setSelection(rawOption, false)
                    picker.onItemSelectedListener?.onItemSelected(
                        picker,
                        null,
                        rawOption,
                        picker.getItemIdAtPosition(rawOption),
                    )
                }
            }
        }
        renderSelection()
    }

    private fun localeTag(configuration: Configuration): String =
        configuration.locales[0]?.toLanguageTag().orEmpty()

    private fun isIdleForLocaleRefresh(): Boolean =
        activityStarted &&
            currentOperation == null &&
            pendingBackup == null &&
            pendingIsoConfirmation == null &&
            pendingActivityRequest == null &&
            pendingExportTreeCallback == null &&
            openDialogCount == 0

    private fun scheduleLocaleRefreshIfIdle() {
        if (!pendingLocaleRefresh || localeRefreshPosted) return
        localeRefreshPosted = true
        main.post {
            localeRefreshPosted = false
            refreshForLocaleIfIdle()
        }
    }

    private fun refreshForLocaleIfIdle() {
        if (!pendingLocaleRefresh || isFinishing || isDestroyed) return
        if (!isIdleForLocaleRefresh()) return
        pendingLocaleRefresh = false
        recreate()
    }

    private fun AlertDialog.trackedDialog(): AlertDialog = apply {
        openDialogCount++
        setOnDismissListener {
            openDialogCount = (openDialogCount - 1).coerceAtLeast(0)
            scheduleLocaleRefreshIfIdle()
        }
    }

    @Suppress("DEPRECATION")
    private fun styleSystemBars() {
        window.statusBarColor = ui.background
        window.navigationBarColor = ui.background

        var flags = 0
        if (!ui.isDark) {
            flags = flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        }
        if (!ui.isDark && Build.VERSION.SDK_INT >= 26) {
            flags = flags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
        window.decorView.systemUiVisibility = flags
    }

    @Deprecated("Uses classic Activity result API to avoid adding dependencies.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (pendingActivityRequest == requestCode) pendingActivityRequest = null
        if (requestCode == REQ_CREATE_BACKUP) {
            handleBackupPickerResult(resultCode, data?.data)
            scheduleLocaleRefreshIfIdle()
            return
        }
        if (resultCode != RESULT_OK) {
            if (requestCode == REQ_PICK_RECOVERY_EXPORT_TREE) pendingExportTreeCallback = null
            scheduleLocaleRefreshIfIdle()
            return
        }

        safeAction(getString(R.string.main_action_handling_document)) {
            val uri = data?.data
            if (uri == null) {
                if (requestCode == REQ_PICK_RECOVERY_EXPORT_TREE) pendingExportTreeCallback = null
                setStatus(getString(R.string.main_no_document_uri))
                return@safeAction
            }

            when (requestCode) {
                REQ_PICK_IMAGE -> {
                    contentResolver.takePersistableUriPermissionSafe(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    selectedImage = AndroidUriImageSource.from(contentResolver, uri)
                    bootMode = BootMode.Image
                    renderSelection()
                }
                REQ_PICK_EXTRACT_TREE -> {
                    contentResolver.takePersistableUriPermissionSafe(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                    )
                    extractZipToTree(uri)
                }
                REQ_PICK_RECOVERY_EXPORT_TREE -> {
                    contentResolver.takePersistableUriPermissionSafe(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                    )
                    val cb = pendingExportTreeCallback
                    pendingExportTreeCallback = null
                    cb?.invoke(uri)
                }
            }
        }
        scheduleLocaleRefreshIfIdle()
    }

    @Suppress("DEPRECATION")
    private fun buildUi(): View {
        val root = ScrollView(this).apply {
            setBackgroundColor(ui.background)
            isFillViewport = false
            clipToPadding = true
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(20))
        }
        mainScroll = root
        root.addView(content)
        root.setOnApplyWindowInsetsListener { view, insets ->
            val bottomInset = maxOf(insets.systemWindowInsetBottom, dp(48))
            view.setPadding(0, insets.systemWindowInsetTop, 0, bottomInset)
            content.setPadding(dp(14), dp(14), dp(14), dp(20))
            insets
        }

        content.addView(headerView())

        // Top-level 4-tab bar for Write / Format / Health / Recover
        tabWriteButton = actionButton(getString(R.string.main_tab_write), ButtonTone.Primary) { switchTab(RufidTab.Write) }
        tabFormatButton = actionButton(getString(R.string.main_tab_format), ButtonTone.Secondary) { switchTab(RufidTab.Format) }
        tabHealthButton = actionButton(getString(R.string.main_tab_health), ButtonTone.Secondary) { switchTab(RufidTab.Health) }
        tabRecoverButton = actionButton(getString(R.string.main_tab_recover), ButtonTone.Secondary) { switchTab(RufidTab.Recover) }
        content.addView(buttonRow(
            tabWriteButton,
            tabFormatButton,
            tabHealthButton,
            tabRecoverButton,
            adaptiveGrid = true,
        ).apply {
            (layoutParams as LinearLayout.LayoutParams).bottomMargin = dp(10)
        })

        imageText = formValueText(getString(R.string.main_no_boot_image_selected))
        deviceText = formValueText(getString(R.string.main_no_usb_device_selected))
        bootModeText = formValueText(getString(R.string.main_boot_mode_disk_iso))
        statusText = infoText(getString(R.string.main_status_ready))
        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            progressTintList = ColorStateList.valueOf(ui.primary)
            progressBackgroundTintList = ColorStateList.valueOf(ui.stroke)
        }

        // Shared USB drive selector (visible across all tabs)
        content.addView(panel(getString(R.string.main_panel_usb_target)) {
            addView(formRow(
                label = getString(R.string.main_label_device),
                value = deviceText,
                action = actionButton(getString(R.string.main_button_scan), ButtonTone.Secondary) { refreshDevices() },
            ))
            cancelButton = actionButton(getString(R.string.main_button_cancel), ButtonTone.Secondary) { cancelCurrentOperation() }
            addView(buttonRow(
                actionButton(getString(R.string.main_button_choose), ButtonTone.Secondary) { chooseUsbDevice() },
                actionButton(getString(R.string.main_button_permission), ButtonTone.Secondary) { requestSelectedUsbPermission() },
                cancelButton,
            ))
        })

        content.addView(buttonRow(
            actionButton(getString(R.string.main_button_read_check), ButtonTone.Primary) { confirmReadCheck() },
            actionButton(getString(R.string.main_button_results), ButtonTone.Secondary) { showUsbReports() },
        ).apply { (layoutParams as LinearLayout.LayoutParams).apply { topMargin = 0; bottomMargin = dp(12) } })

        // Shared status & progress banner
        content.addView(statusPanel())

        // Tab 1: WRITE (Rufus-like write workflow + Windows customizations + auto-verify)
        writeTabContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        writeTabContainer.addView(panel(getString(R.string.main_panel_boot_source)) {
            addView(formRow(
                label = getString(R.string.main_label_boot_selection),
                value = imageText,
                action = actionButton(getString(R.string.main_button_select), ButtonTone.Primary) {
                    setBootMode(BootMode.Image)
                    pickImage()
                },
            ))
            addView(TextView(this@MainActivity).apply {
                text = getString(R.string.main_label_image_option)
                textSize = 11f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(ui.muted)
                includeFontPadding = false
                setPadding(0, dp(12), 0, dp(4))
            })
            imageModeButton = actionButton(getString(R.string.main_button_iso_img), ButtonTone.Secondary) { setBootMode(BootMode.Image) }
            urlModeButton = actionButton(getString(R.string.main_button_url), ButtonTone.Secondary) { setBootMode(BootMode.Url) }
            freeDosModeButton = actionButton(getString(R.string.main_button_freedos), ButtonTone.Secondary) { setBootMode(BootMode.FreeDos) }
            addView(buttonRow(imageModeButton, urlModeButton, freeDosModeButton))
            urlInput = EditText(this@MainActivity).apply {
                hint = getString(R.string.main_hint_direct_image_url)
                inputType = InputType.TYPE_TEXT_VARIATION_URI
                textSize = 14f
                setSingleLine(true)
                setText(restoredUrl)
                setTextColor(ui.text)
                setHintTextColor(ui.muted)
                background = roundedDrawable(ui.field, ui.stroke, dp(8))
                minHeight = dp(42)
                setPadding(dp(12), 0, dp(12), 0)
            }
            urlRow = formRow(
                label = getString(R.string.main_label_download),
                value = urlInput,
            ).apply {
                visibility = View.GONE
            }
            addView(urlRow)
            checksumInput = EditText(this@MainActivity).apply {
                hint = getString(R.string.main_hint_expected_sha256)
                inputType = InputType.TYPE_TEXT_VARIATION_URI
                textSize = 14f
                setSingleLine(true)
                setText(restoredChecksum)
                setTextColor(ui.text)
                setHintTextColor(ui.muted)
                background = roundedDrawable(ui.field, ui.stroke, dp(8))
                minHeight = dp(42)
                setPadding(dp(12), 0, dp(12), 0)
            }
            checksumRow = formRow(
                label = getString(R.string.main_label_checksum),
                value = checksumInput,
            ).apply {
                visibility = View.GONE
            }
            addView(checksumRow)
            officialIsoRow = actionButton(getString(R.string.main_button_select_current_iso), ButtonTone.Primary) {
                showOfficialImages()
            }.apply {
                visibility = View.GONE
            }
            addView(officialIsoRow)
        })

        writeTabContainer.addView(panel(getString(R.string.main_panel_write_method)) {
            imageWriteModeText = formValueText(imageWriteMode.uiName())
            addView(formRow(getString(R.string.main_label_selected_method), imageWriteModeText))
            rawWriteModeButton = actionButton(getString(R.string.main_button_raw_dd), ButtonTone.Primary) {
                setImageWriteMode(IsoWriteMode.RawImage)
            }
            windowsFat32ModeButton = actionButton(getString(R.string.main_button_win_fat32), ButtonTone.Secondary) {
                setImageWriteMode(IsoWriteMode.WindowsFat32)
            }
            windowsNtfsMbrModeButton = actionButton(getString(R.string.main_button_win_ntfs_mbr), ButtonTone.Secondary) {
                setImageWriteMode(IsoWriteMode.WindowsNtfsMbr)
            }
            windowsNtfsGptModeButton = actionButton(getString(R.string.main_button_win_ntfs_gpt), ButtonTone.Secondary) {
                setImageWriteMode(IsoWriteMode.WindowsNtfsGpt)
            }
            winPeFat32ModeButton = actionButton(getString(R.string.main_write_mode_winpe_fat32)) {
                setImageWriteMode(IsoWriteMode.WinPeFat32)
            }
            addView(buttonRow(rawWriteModeButton, windowsFat32ModeButton))
            addView(buttonRow(windowsNtfsMbrModeButton, windowsNtfsGptModeButton))
            addView(winPeFat32ModeButton)

            rawOptions = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                if (Build.VERSION.SDK_INT >= 28) {
                    rawPicker = android.widget.Spinner(this@MainActivity).apply {
                        adapter = android.widget.ArrayAdapter(this@MainActivity,
                            android.R.layout.simple_spinner_dropdown_item,
                            listOf(
                                getString(R.string.main_raw_option_adaptive),
                                getString(R.string.main_raw_option_peak_256_kib),
                                getString(R.string.main_raw_option_peak_1_mib),
                                getString(R.string.main_raw_option_1_mib_usb_8_mib_reads),
                                getString(R.string.main_raw_option_256_kib_usb_8_mib_reads),
                                getString(R.string.main_raw_option_1_mib_usb_8_mib_writes),
                                getString(R.string.main_raw_option_256_kib_usb_8_mib_writes),
                                getString(R.string.main_raw_option_direct_8_mib_writes_24_mib_reads),
                            ))
                        contentDescription = getString(R.string.main_raw_picker_content_description)
                        minimumHeight = dp(48)
                    }
                    addView(rawPicker)
                }
                val defaultNote = getString(R.string.main_raw_note_default)
                val note = infoText(defaultNote)
                addView(note)
                val verify = CheckBox(this@MainActivity).apply {
                    text = getString(R.string.main_verify_again_after_write)
                    textSize = 13f
                    setTextColor(ui.text)
                    buttonTintList = ColorStateList.valueOf(ui.primary)
                    isChecked = autoVerifyAfterWrite
                    setOnCheckedChangeListener { _, checked -> autoVerifyAfterWrite = checked }
                }
                addView(verify)
                rawPicker?.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                    override fun onNothingSelected(parent: AdapterView<*>?) = Unit
                    override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                        verify.visibility = if (position in 3..7) View.GONE else View.VISIBLE
                        note.text = if (position == 7) {
                            getString(R.string.main_raw_note_direct)
                        } else if (position in 5..6) {
                            getString(R.string.main_raw_note_large_writes)
                        } else if (position in 3..4) {
                            getString(R.string.main_raw_note_extended)
                        } else defaultNote
                    }
                }
            }
            addView(rawOptions)

            windowsOptionsContainer = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
                setPadding(0, dp(8), 0, 0)
                addView(TextView(this@MainActivity).apply {
                    text = getString(R.string.main_windows_customizations_title)
                    textSize = 11.5f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(ui.muted)
                    setPadding(0, dp(4), 0, dp(2))
                })
                addView(CheckBox(this@MainActivity).apply {
                    text = getString(R.string.main_windows_bypass_hardware_checks)
                    textSize = 12.5f
                    setTextColor(ui.text)
                    buttonTintList = ColorStateList.valueOf(ui.primary)
                    isChecked = windowsCustomizations.bypassHardwareRequirements
                    setOnCheckedChangeListener { _, c ->
                        windowsCustomizations = windowsCustomizations.copy(bypassHardwareRequirements = c)
                    }
                })
                addView(CheckBox(this@MainActivity).apply {
                    text = getString(R.string.main_windows_bypass_online_account)
                    textSize = 12.5f
                    setTextColor(ui.text)
                    buttonTintList = ColorStateList.valueOf(ui.primary)
                    isChecked = windowsCustomizations.bypassOnlineAccount
                    setOnCheckedChangeListener { _, c ->
                        windowsCustomizations = windowsCustomizations.copy(bypassOnlineAccount = c)
                    }
                })
                addView(CheckBox(this@MainActivity).apply {
                    text = getString(R.string.main_windows_disable_bitlocker)
                    textSize = 12.5f
                    setTextColor(ui.text)
                    buttonTintList = ColorStateList.valueOf(ui.primary)
                    isChecked = windowsCustomizations.disableBitLocker
                    setOnCheckedChangeListener { _, c ->
                        windowsCustomizations = windowsCustomizations.copy(disableBitLocker = c)
                    }
                })
                addView(CheckBox(this@MainActivity).apply {
                    text = getString(R.string.main_windows_skip_oobe_privacy)
                    textSize = 12.5f
                    setTextColor(ui.text)
                    buttonTintList = ColorStateList.valueOf(ui.primary)
                    isChecked = windowsCustomizations.skipPrivacyQuestions
                    setOnCheckedChangeListener { _, c ->
                        windowsCustomizations = windowsCustomizations.copy(skipPrivacyQuestions = c)
                    }
                })
            }
            addView(windowsOptionsContainer)
        })

        writeTabContainer.addView(panel(getString(R.string.main_panel_write)) {
            addView(buttonRow(
                actionButton(getString(R.string.main_button_start), ButtonTone.Danger) { startSelectedBootWrite() },
                actionButton(getString(R.string.main_button_verify), ButtonTone.Primary) { verifySelectedImage() },
            ))
            addView(buttonRow(
                actionButton(getString(R.string.main_button_tools), ButtonTone.Secondary) { showTools() },
                actionButton(getString(R.string.main_button_backup_usb), ButtonTone.Secondary) { pickBackupOutput() },
            ))
        })
        content.addView(writeTabContainer)

        val hostCallbacks = buildHostCallbacks()
        formatController = FormatAndTestController(hostCallbacks)
        healthController = HealthAndRescueController(hostCallbacks)
        recoverController = BrowseAndRecoverController(hostCallbacks)

        formatTabView = formatController.buildView().apply { visibility = View.GONE }
        healthTabView = healthController.buildView().apply { visibility = View.GONE }
        recoverTabView = recoverController.buildView().apply { visibility = View.GONE }
        content.addView(formatTabView)
        content.addView(healthTabView)
        content.addView(recoverTabView)

        return root
    }

    private fun switchTab(tab: RufidTab) {
        activeTab = tab
        writeTabContainer.visibility = if (tab == RufidTab.Write) View.VISIBLE else View.GONE
        formatTabView.visibility = if (tab == RufidTab.Format) View.VISIBLE else View.GONE
        healthTabView.visibility = if (tab == RufidTab.Health) View.VISIBLE else View.GONE
        recoverTabView.visibility = if (tab == RufidTab.Recover) View.VISIBLE else View.GONE
        applyButtonStyle(tabWriteButton, if (tab == RufidTab.Write) ButtonTone.Primary else ButtonTone.Secondary)
        applyButtonStyle(tabFormatButton, if (tab == RufidTab.Format) ButtonTone.Primary else ButtonTone.Secondary)
        applyButtonStyle(tabHealthButton, if (tab == RufidTab.Health) ButtonTone.Primary else ButtonTone.Secondary)
        applyButtonStyle(tabRecoverButton, if (tab == RufidTab.Recover) ButtonTone.Primary else ButtonTone.Secondary)
    }

    private fun buildHostCallbacks(): RufidHostCallbacks = object : RufidHostCallbacks {
        override val context: Context get() = this@MainActivity
        override val palette: RufidPalette get() = RufidPalette.from(this@MainActivity)
        override fun requireAuthorizedUsbDevice(): UsbMassStorageDevice? {
            val device = selectedDevice
            if (device == null) {
                setStatus(getString(R.string.main_status_select_usb_device_first))
                return null
            }
            if (!usbManager.hasPermission(device.device)) {
                requestSelectedUsbPermission()
                return null
            }
            return device
        }
        override fun runIo(title: String, work: (CancellationToken) -> Unit) = this@MainActivity.runIo(title, work)
        override fun postProgress(message: String, percent: Int) = this@MainActivity.postProgress(message, percent)
        override fun postStatus(message: String) = this@MainActivity.postStatus(message)
        override fun postUi(action: () -> Unit) {
            main.post {
                if (!isDestroyed) safeAction(getString(R.string.main_action_ui_update), action)
            }
        }
        override fun showMessage(title: String, message: String) = this@MainActivity.showMessage(title, message)
        override fun requestExportTree(onTreeSelected: (Uri) -> Unit) {
            pendingExportTreeCallback = onTreeSelected
            pendingActivityRequest = REQ_PICK_RECOVERY_EXPORT_TREE
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
                )
            }
            startActivityForResult(intent, REQ_PICK_RECOVERY_EXPORT_TREE)
        }
    }

    private fun headerView(): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(16))

            addView(ImageView(this@MainActivity).apply {
                setImageResource(R.mipmap.ic_launcher)
                adjustViewBounds = true
            }, LinearLayout.LayoutParams(dp(50), dp(50)).apply {
                rightMargin = dp(12)
            })

            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(this@MainActivity).apply {
                    text = "Rufid"
                    textSize = 26f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(ui.text)
                    includeFontPadding = false
                })
                addView(TextView(this@MainActivity).apply {
                    text = getString(R.string.main_header_subtitle)
                    textSize = 13f
                    setTextColor(ui.muted)
                    includeFontPadding = false
                })
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

            languageButton = Button(this@MainActivity).apply {
                text = getString(R.string.language_button)
                contentDescription = getString(R.string.language_button)
                isAllCaps = false
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(if (ui.isDark) ui.primary else ui.success)
                gravity = Gravity.CENTER
                background = roundedDrawable(ui.primarySoft, ui.primary, dp(8))
                setPadding(dp(10), dp(6), dp(10), dp(6))
                minWidth = dp(48)
                minimumWidth = dp(48)
                minHeight = dp(48)
                minimumHeight = dp(48)
                isSingleLine = false
                setHorizontallyScrolling(false)
                includeFontPadding = false
                setOnClickListener { openLanguageDialog() }
            }
            addView(languageButton, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                leftMargin = dp(8)
            })
        }

    private fun openLanguageDialog() {
        if (!canChangeLanguage()) {
            setStatus(getString(R.string.language_switch_blocked))
            return
        }
        val choices = AppLanguages.choices(this)
        val current = AppLanguages.selectedTag(this)
        val checked = choices.indexOfFirst { it.tag == current }.coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle(R.string.language_dialog_title)
            .setSingleChoiceItems(choices.map { it.label }.toTypedArray(), checked) { dialog, which ->
                dialog.dismiss()
                applyLanguageChoice(choices[which].tag)
            }
            .setNegativeButton(R.string.main_dialog_cancel, null)
            .show()
            .trackedDialog()
    }

    private fun applyLanguageChoice(tag: String) {
        if (!canChangeLanguage()) {
            setStatus(getString(R.string.language_switch_blocked))
            return
        }
        if (tag == AppLanguages.selectedTag(this)) return
        AppLanguages.applySelection(this, tag)
    }

    private fun canChangeLanguage(): Boolean =
        currentOperation == null && pendingBackup == null && pendingIsoConfirmation == null

    private fun statusPanel(): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedDrawable(ui.surface, ui.stroke, dp(8))
            elevation = if (ui.isDark) 0f else dp(1).toFloat()
            setPadding(dp(12), dp(10), dp(12), dp(10))
            addView(sectionHeader(getString(R.string.main_section_status)))
            addView(progressBar, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(8),
            ).apply {
                topMargin = dp(10)
                bottomMargin = dp(8)
            })
            addView(statusText)
        }.also { it.layoutParams = spacedParams(bottom = dp(14)) }

    private fun panel(title: String, configure: LinearLayout.() -> Unit): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedDrawable(ui.surface, ui.stroke, dp(8))
            elevation = if (ui.isDark) 0f else dp(1).toFloat()
            setPadding(dp(12), dp(10), dp(12), dp(12))
            addView(sectionHeader(title))
            configure()
        }.also { it.layoutParams = spacedParams(bottom = dp(10)) }

    private fun sectionHeader(title: String): TextView =
        TextView(this).apply {
            text = title
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ui.text)
            includeFontPadding = false
            setPadding(0, 0, 0, dp(8))
        }

    private fun infoText(initial: String): TextView =
        TextView(this).apply {
            text = initial
            textSize = 14f
            setTextColor(ui.muted)
            setLineSpacing(0f, 1.08f)
            setPadding(0, 0, 0, dp(10))
        }

    private fun formValueText(initial: String): TextView =
        TextView(this).apply {
            text = initial
            textSize = 13f
            setTextColor(ui.text)
            setLineSpacing(0f, 1.08f)
            gravity = Gravity.CENTER_VERTICAL
            minHeight = dp(40)
            background = roundedDrawable(ui.field, ui.stroke, dp(8))
            setPadding(dp(10), dp(5), dp(10), dp(5))
        }

    private fun buttonRow(vararg buttons: Button, adaptiveGrid: Boolean = false): View =
        RufidButtonRow(this, buttons, dp(8), adaptiveGrid = adaptiveGrid).also {
            it.layoutParams = spacedParams(top = dp(8))
        }

    private fun actionButton(label: String, tone: ButtonTone = ButtonTone.Secondary, action: () -> Unit): Button =
        Button(this).apply {
            text = label
            gravity = Gravity.CENTER
            isAllCaps = false
            setSingleLine(false)
            ellipsize = null
            setHorizontallyScrolling(false)
            textSize = 12f
            minHeight = dp(48)
            minimumHeight = dp(48)
            setPadding(dp(8), dp(6), dp(8), dp(6))
            applyButtonStyle(this, tone)
            setOnClickListener { safeAction(label, action) }
            layoutParams = spacedParams(top = dp(8))
        }

    private fun formRow(label: String, value: View, action: Button? = null): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, 0)
            addView(TextView(this@MainActivity).apply {
                text = label
                textSize = 11f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(ui.muted)
                includeFontPadding = false
                setPadding(0, 0, 0, dp(4))
            })
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                setBaselineAligned(false)
                gravity = Gravity.CENTER_VERTICAL
                addView(value, LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f,
                ))
                if (action != null) {
                    addView(action, LinearLayout.LayoutParams(
                        dp(96),
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        leftMargin = dp(8)
                    })
                }
            })
        }.also { it.layoutParams = spacedParams(top = dp(6)) }

    private fun formValuePair(label: String, value: String): View =
        formRow(label, formValueText(value))

    private fun compactOptionRow(
        leftLabel: String,
        leftValue: String,
        rightLabel: String,
        rightValue: String,
    ): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(compactOption(leftLabel, leftValue), LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f,
            ))
            addView(compactOption(rightLabel, rightValue), LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f,
            ).apply {
                leftMargin = dp(8)
            })
        }.also { it.layoutParams = spacedParams(top = dp(6)) }

    private fun compactOption(label: String, value: String): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@MainActivity).apply {
                text = label
                textSize = 11f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(ui.muted)
                includeFontPadding = false
                setPadding(0, 0, 0, dp(4))
            })
            addView(formValueText(value))
        }

    private fun spacedParams(
        top: Int = 0,
        bottom: Int = 0,
    ): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            topMargin = top
            bottomMargin = bottom
        }

    private fun roundedDrawable(fillColor: Int, strokeColor: Int, radius: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            color = android.content.res.ColorStateList.valueOf(fillColor)
            cornerRadius = radius.toFloat()
            setStroke(dp(1), strokeColor)
        }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun buttonStyle(tone: ButtonTone): ButtonStyle =
        when (tone) {
            ButtonTone.Primary -> ButtonStyle(ui.primary, ui.primary, ui.onAccent)
            ButtonTone.Secondary -> ButtonStyle(ui.surfaceAlt, ui.stroke, ui.text)
            ButtonTone.Danger -> ButtonStyle(ui.danger, ui.danger, if (ui.isDark) Color.rgb(42, 15, 12) else Color.WHITE)
        }

    private fun applyButtonStyle(button: Button, tone: ButtonTone) {
        val style = buttonStyle(tone)
        button.setTextColor(style.textColor)
        button.background = roundedDrawable(style.fillColor, style.strokeColor, dp(8))
    }

    private data class ButtonStyle(
        val fillColor: Int,
        val strokeColor: Int,
        val textColor: Int,
    )

    private enum class ButtonTone {
        Primary,
        Secondary,
        Danger,
    }

    private fun renderSelection() {
        renderBootSelection()

        val device = selectedDevice
        deviceText.text = if (device == null) {
            getString(R.string.main_no_usb_device_selected)
        } else if (usbManager.hasPermission(device.device)) {
            getString(R.string.main_device_value_permission_granted, device.description())
        } else {
            getString(R.string.main_device_value_permission_needed, device.description())
        }
    }

    private fun setBootMode(mode: BootMode) {
        bootMode = mode
        renderBootSelection()
        val message = when (mode) {
            BootMode.Image -> getString(R.string.main_boot_selection_disk_iso)
            BootMode.Url -> getString(R.string.main_boot_selection_url)
            BootMode.FreeDos -> getString(R.string.main_boot_selection_freedos)
        }
        setStatus(message)
    }

    private fun setImageWriteMode(mode: IsoWriteMode) {
        imageWriteMode = mode
        renderImageWriteMode()
        setStatus(getString(R.string.main_write_method_selected, mode.uiName()))
    }

    private fun renderImageWriteMode() {
        if (::imageWriteModeText.isInitialized) {
            imageWriteModeText.text = when (imageWriteMode) {
                IsoWriteMode.RawImage -> getString(R.string.main_write_mode_raw_detail)
                IsoWriteMode.WindowsFat32 -> getString(R.string.main_write_mode_windows_fat32_detail)
                IsoWriteMode.WindowsNtfsMbr -> getString(R.string.main_write_mode_windows_ntfs_mbr_detail)
                IsoWriteMode.WindowsNtfsGpt -> getString(R.string.main_write_mode_windows_ntfs_gpt_detail)
                IsoWriteMode.WinPeFat32 -> getString(R.string.main_write_mode_winpe_fat32_detail)
            }
        }
        if (::rawWriteModeButton.isInitialized) {
            val enabled = bootMode == BootMode.Image
            listOf(
                rawWriteModeButton to IsoWriteMode.RawImage,
                windowsFat32ModeButton to IsoWriteMode.WindowsFat32,
                windowsNtfsMbrModeButton to IsoWriteMode.WindowsNtfsMbr,
                windowsNtfsGptModeButton to IsoWriteMode.WindowsNtfsGpt,
                winPeFat32ModeButton to IsoWriteMode.WinPeFat32,
            ).forEach { (button, mode) ->
                button.isEnabled = enabled
                applyButtonStyle(button, if (enabled && imageWriteMode == mode) ButtonTone.Primary else ButtonTone.Secondary)
            }
        }
        if (::rawOptions.isInitialized) {
            rawOptions.visibility = if (bootMode == BootMode.Image && imageWriteMode == IsoWriteMode.RawImage)
                View.VISIBLE else View.GONE
        }
        if (::windowsOptionsContainer.isInitialized) {
            val showWinOpts = bootMode == BootMode.Image && imageWriteMode.requiresWindowsInstaller
            windowsOptionsContainer.visibility = if (showWinOpts) View.VISIBLE else View.GONE
        }
    }

    private fun renderBootSelection() {
        val modeLabel = when (bootMode) {
            BootMode.Image -> getString(R.string.main_boot_mode_disk_iso)
            BootMode.Url -> getString(R.string.main_boot_mode_direct_download)
            BootMode.FreeDos -> getString(R.string.main_boot_mode_freedos)
        }
        bootModeText.text = modeLabel
        if (::urlRow.isInitialized) {
            urlRow.visibility = if (bootMode == BootMode.Url) View.VISIBLE else View.GONE
            checksumRow.visibility = if (bootMode == BootMode.Url) View.VISIBLE else View.GONE
        }
        if (::officialIsoRow.isInitialized) {
            officialIsoRow.visibility = if (bootMode == BootMode.Url) View.VISIBLE else View.GONE
        }
        if (::imageModeButton.isInitialized) {
            applyButtonStyle(imageModeButton, if (bootMode == BootMode.Image) ButtonTone.Primary else ButtonTone.Secondary)
            applyButtonStyle(urlModeButton, if (bootMode == BootMode.Url) ButtonTone.Primary else ButtonTone.Secondary)
            applyButtonStyle(freeDosModeButton, if (bootMode == BootMode.FreeDos) ButtonTone.Primary else ButtonTone.Secondary)
        }
        renderImageWriteMode()

        imageText.text = when (bootMode) {
            BootMode.Image -> {
                val image = selectedImage
                if (image == null) {
                    getString(R.string.main_no_boot_image_selected)
                } else {
                    val kind = ImageClassifier.classify(image.name)
                    buildString {
                        appendLine(image.name)
                        append(getString(
                            R.string.main_image_meta,
                            kind.uiName(),
                            localizedImageSize(image.size),
                        ))
                        if (kind == ImageKind.Iso || kind == ImageKind.WindowsIsoCandidate) {
                            appendLine()
                            append(getString(R.string.main_image_pre_write_notice))
                        }
                    }
                }
            }
            BootMode.Url -> {
                val url = if (::urlInput.isInitialized) urlInput.text?.toString()?.trim().orEmpty() else ""
                if (url.isBlank()) getString(R.string.main_enter_direct_image_url) else url
            }
            BootMode.FreeDos -> {
                val size = readPackagedAssetSize(FREEDOS_IMAGE_SIZE_ASSET)
                val packaged = PayloadCatalog.isPackaged(this, "freedos-image")
                if (packaged && size != null) {
                    getString(
                        R.string.main_freedos_packaged_image,
                        ByteFormatter.format(size),
                        FREEDOS_IMAGE_ASSET,
                    )
                } else {
                    getString(R.string.main_freedos_not_packaged)
                }
            }
        }
    }

    private fun pickImage() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        pendingActivityRequest = REQ_PICK_IMAGE
        startActivityForResult(intent, REQ_PICK_IMAGE)
    }

    private fun pickBackupOutput() {
        if (isFinishing || isDestroyed || pendingBackup != null) return
        if (currentOperation != null) {
            showBackupStatus(getString(R.string.main_status_another_operation_running))
            return
        }
        val device = selectedDevice
        if (device == null) {
            showBackupStatus(getString(R.string.main_status_select_usb_device_first))
            return
        }
        if (!usbManager.hasPermission(device.device)) {
            requestSelectedUsbPermission()
            return
        }
        val generation = usbGeneration
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.main_backup_format_title))
            .setItems(backupFormatLabels()) { _, which ->
                if (!isFinishing && !isDestroyed) {
                    if (generation != usbGeneration || !usbManager.hasPermission(device.device)) {
                        showBackupStatus(getString(R.string.backup_error_usb_changed, device.label))
                    } else {
                        startBackupPreflight(backupFormatForChoice(which))
                    }
                }
            }
            .show()
            .trackedDialog()
    }

    internal fun backupFormatLabels(): Array<String> = arrayOf(
        getString(R.string.main_backup_format_raw),
        getString(R.string.main_backup_format_gzip),
        getString(R.string.backup_format_iso),
    )

    internal fun backupFormatForChoice(which: Int): BackupFormat = when (which) {
        0 -> BackupFormat.Raw
        1 -> BackupFormat.Gzip
        2 -> BackupFormat.IsoVolume
        else -> error("Unknown backup format choice: $which")
    }

    private fun backupIdentityStillValid(device: UsbMassStorageDevice, identity: BackupIdentity): Boolean {
        if (identity.generation != usbGeneration) return false
        if (selectedDevice?.target != identity.target || device.target != identity.target) return false
        return try {
            requireSameTarget(device, identity.generation)
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun startBackupPreflight(format: BackupFormat) {
        if (isFinishing || isDestroyed || pendingBackup != null) return
        if (currentOperation != null) {
            showBackupStatus(getString(R.string.main_status_another_operation_running))
            return
        }
        val device = selectedDevice
        if (device == null) {
            showBackupStatus(getString(R.string.main_status_select_usb_device_first))
            return
        }
        if (!usbManager.hasPermission(device.device)) {
            requestSelectedUsbPermission()
            return
        }
        val identity = BackupIdentity(
            generation = usbGeneration,
            target = device.target,
            label = device.label,
        )
        if (!backupIdentityStillValid(device, identity)) {
            showBackupStatus(getString(R.string.backup_error_usb_changed, device.label))
            return
        }
        val title = getString(
            if (format == BackupFormat.IsoVolume) R.string.backup_title_checking_iso
            else R.string.backup_title_checking_usb,
        )
        runIoOperation(
            title = title,
            work = { token ->
                token.throwIfCancelled()
                UsbDeviceOpener.open(device).useBlockDevice { blockDevice ->
                    token.throwIfCancelled()
                    BackupExporter.preflight(format, blockDevice, token)
                }
            },
        ) { outcome ->
            handleBackupPreflightOutcome(format, device, identity, outcome)
        }
        revealBackupStatus()
    }

    private fun handleBackupPreflightOutcome(
        format: BackupFormat,
        device: UsbMassStorageDevice,
        identity: BackupIdentity,
        outcome: IoResult<BackupPreflightOutcome>,
    ) {
        if (isFinishing || isDestroyed) return
        when (outcome) {
            is IoResult.Success -> {
                if (!backupIdentityStillValid(device, identity)) {
                    showBackupStatus(getString(R.string.backup_error_usb_changed, identity.label))
                    return
                }
                when (val preflight = outcome.value) {
                    is BackupPreflightOutcome.Ready -> {
                        if (format == BackupFormat.IsoVolume) {
                            val exportBytes = preflight.exportByteCount
                            if (exportBytes == null) {
                                showBackupStatus(
                                    getString(R.string.backup_error_source_changed, identity.label),
                                )
                            } else {
                                showIsoExportConfirmation(
                                    identity = identity,
                                    capacityBytes = preflight.capacityBytes,
                                    exportBytes = exportBytes,
                                )
                            }
                        } else {
                            showBackupStatus(getString(R.string.backup_status_source_ready, identity.label))
                            launchBackupPicker(
                                request = BackupRequest(
                                    format = format,
                                    identity = identity,
                                    capacityBytes = preflight.capacityBytes,
                                ),
                                device = device,
                            )
                        }
                    }
                    is BackupPreflightOutcome.UnsupportedIso -> showIsoUnsupported(device)
                }
            }
            IoResult.Cancelled -> showBackupStatus(getString(R.string.backup_status_cancelled_clean))
            is IoResult.Failure -> {
                val error = outcome.error
                if (error is SecurityException || error is IllegalArgumentException) {
                    showBackupStatus(getString(R.string.backup_error_usb_changed, identity.label))
                } else {
                    showBackupStatus(
                        getString(
                            R.string.backup_error_check_failed,
                            identity.label,
                            LastErrorReport.userMessage(error),
                        ),
                    )
                }
            }
        }
    }

    private fun showIsoExportConfirmation(
        identity: BackupIdentity,
        capacityBytes: Long,
        exportBytes: Long,
    ) {
        if (isFinishing || isDestroyed || pendingBackup != null) return
        val size = getString(R.string.backup_size_with_bytes, ByteFormatter.format(exportBytes), exportBytes)
        showBackupStatus(getString(R.string.backup_status_iso_ready, identity.label, size))
        pendingIsoConfirmation = PendingIsoConfirmation(identity, capacityBytes, exportBytes)
        if (activityStarted) presentPendingIsoConfirmation()
    }

    private fun presentPendingIsoConfirmation() {
        val pending = pendingIsoConfirmation ?: return
        if (isFinishing || isDestroyed || !activityStarted) return
        if (pendingBackup != null || currentOperation != null) return
        pendingIsoConfirmation = null
        val device = selectedDevice
        if (device == null || !backupIdentityStillValid(device, pending.identity)) {
            showBackupStatus(getString(R.string.backup_error_usb_changed, pending.identity.label))
            return
        }
        val size = getString(
            R.string.backup_size_with_bytes,
            ByteFormatter.format(pending.exportBytes),
            pending.exportBytes,
        )
        val fileName = BackupFormat.IsoVolume.suggestedFileName
        showIsoExportConfirmationDialog(
            deviceDescription = device.description(),
            size = size,
            fileName = fileName,
            onConfirm = {
                if (!isFinishing && !isDestroyed && pendingBackup == null && currentOperation == null) {
                    val currentDevice = selectedDevice
                    if (currentDevice == null || !backupIdentityStillValid(currentDevice, pending.identity)) {
                        showBackupStatus(getString(R.string.backup_error_usb_changed, pending.identity.label))
                    } else {
                        launchBackupPicker(
                            request = BackupRequest(
                                format = BackupFormat.IsoVolume,
                                identity = pending.identity,
                                capacityBytes = pending.capacityBytes,
                                exportByteCount = pending.exportBytes,
                            ),
                            device = currentDevice,
                        )
                    }
                }
            },
        )
    }

    internal fun showIsoExportConfirmationDialog(
        deviceDescription: String,
        size: String,
        fileName: String,
        onConfirm: () -> Unit,
    ) {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.backup_iso_confirm_title))
            .setMessage(getString(R.string.backup_iso_confirm_message, deviceDescription, size, fileName))
            .setNegativeButton(getString(R.string.main_dialog_cancel)) { _, _ -> cancelIsoExport() }
            .setPositiveButton(getString(R.string.backup_action_choose_iso)) { _, _ -> onConfirm() }
            .setOnCancelListener { cancelIsoExport() }
            .show()
            .trackedDialog()
    }

    private fun cancelIsoExport() {
        pendingIsoConfirmation = null
        if (!isFinishing && !isDestroyed) {
            showBackupStatus(getString(R.string.backup_status_cancelled_clean))
        }
    }

    private fun showIsoUnsupported(device: UsbMassStorageDevice) {
        if (isFinishing || isDestroyed) return
        showBackupStatus(getString(R.string.backup_status_iso_unsupported, device.label))
        if (!activityStarted) return
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.backup_iso_unsupported_title))
            .setMessage(getString(R.string.backup_iso_unsupported_message, device.description()))
            .setPositiveButton(getString(R.string.main_dialog_ok), null)
            .show()
            .trackedDialog()
    }

    private fun launchBackupPicker(request: BackupRequest, device: UsbMassStorageDevice) {
        if (isFinishing || isDestroyed || pendingBackup != null) return
        if (currentOperation != null) {
            showBackupStatus(getString(R.string.main_status_another_operation_running))
            return
        }
        if (!backupIdentityStillValid(device, request.identity)) {
            showBackupStatus(getString(R.string.backup_error_usb_changed, request.identity.label))
            return
        }
        pendingBackup = PendingBackup(request, device)
        pendingActivityRequest = REQ_CREATE_BACKUP
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/octet-stream"
            putExtra(Intent.EXTRA_TITLE, request.format.suggestedFileName)
            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        try {
            startActivityForResult(intent, REQ_CREATE_BACKUP)
        } catch (error: Throwable) {
            pendingBackup = null
            pendingActivityRequest = null
            LastErrorReport.write(this, getString(R.string.main_action_backup_usb_to_image), error)
            showBackupStatus(
                getString(
                    R.string.backup_error_picker_failed,
                    request.identity.label,
                    LastErrorReport.userMessage(error),
                ),
            )
        }
    }

    private fun handleBackupPickerResult(resultCode: Int, uri: Uri?) {
        if (isFinishing || isDestroyed) {
            pendingBackup = null
            return
        }
        val pending = pendingBackup
        pendingBackup = null
        val decision = resolveBackupPickerResult(
            succeeded = resultCode == RESULT_OK,
            pendingRequest = pending?.request,
            hasUri = uri != null,
        )
        when (decision) {
            BackupPickerDecision.Cancelled ->
                showBackupStatus(getString(R.string.backup_status_cancelled_clean))
            BackupPickerDecision.Expired ->
                showBackupStatus(getString(R.string.backup_status_picker_expired))
            BackupPickerDecision.NoDocument ->
                showBackupStatus(getString(R.string.backup_status_no_document))
            is BackupPickerDecision.Proceed -> {
                val active = pending
                val chosenUri = uri
                if (active == null || chosenUri == null) {
                    showBackupStatus(getString(R.string.backup_status_picker_expired))
                    return
                }
                if (!backupIdentityStillValid(active.device, decision.request.identity)) {
                    showBackupStatus(getString(R.string.backup_error_usb_changed, decision.request.identity.label))
                    return
                }
                startBackup(decision.request, active.device, chosenUri)
            }
        }
    }

    private fun startBackup(request: BackupRequest, device: UsbMassStorageDevice, outputUri: Uri) {
        if (isFinishing || isDestroyed) return
        if (currentOperation != null) {
            showBackupStatus(getString(R.string.main_status_another_operation_running))
            return
        }
        if (!backupIdentityStillValid(device, request.identity)) {
            showBackupStatus(getString(R.string.backup_error_usb_changed, request.identity.label))
            return
        }
        val title = getString(
            when (request.format) {
                BackupFormat.IsoVolume -> R.string.backup_title_creating_iso
                BackupFormat.Gzip -> R.string.main_title_creating_compressed_backup
                BackupFormat.Raw -> R.string.main_title_creating_backup
            },
        )
        val displayName = AtomicReference(request.format.suggestedFileName)
        val outputStarted = AtomicBoolean(false)
        runIoOperation(
            title = title,
            work = { token ->
                token.throwIfCancelled()
                if (!backupIdentityStillValid(device, request.identity)) throw BackupSourceChangedException()
                displayName.set(documentDisplayName(outputUri, request.format.suggestedFileName))
                token.throwIfCancelled()
                UsbDeviceOpener.open(device).useBlockDevice { blockDevice ->
                    val byteCount = BackupExporter.verifiedByteCount(request, blockDevice, token)
                    token.throwIfCancelled()
                    if (!backupIdentityStillValid(device, request.identity)) throw BackupSourceChangedException()
                    val output = openBackupOutput(outputUri)
                    outputStarted.set(true)
                    output.use {
                        BlockDeviceBackup(blockDevice).backup(
                            output = it,
                            byteCount = byteCount,
                            compressGzip = request.format.compressGzip,
                            cancellationToken = token,
                        ) { progress ->
                            postProgress(
                                getString(
                                    R.string.main_progress_backup,
                                    progress.percent,
                                    ByteFormatter.format(progress.bytesDone),
                                ),
                                progress.percent,
                            )
                        }
                    }
                    token.throwIfCancelled()
                }
            },
        ) { outcome ->
            handleBackupOutcome(request, displayName.get(), outputStarted.get(), outcome)
        }
        revealBackupStatus()
    }

    private fun openBackupOutput(uri: Uri): OutputStream {
        var failure: Throwable? = null
        for (mode in listOf("wt", "w")) {
            try {
                val stream = contentResolver.openOutputStream(uri, mode)
                if (stream != null) return stream
                if (failure == null) {
                    failure = IOException(getString(R.string.main_error_open_backup_output))
                }
            } catch (error: SecurityException) {
                throw error
            } catch (error: IllegalArgumentException) {
                if (failure == null) failure = error
            } catch (error: UnsupportedOperationException) {
                if (failure == null) failure = error
            } catch (error: FileNotFoundException) {
                if (failure == null) failure = error
            }
        }
        val cause = failure
        if (cause != null) throw IOException(getString(R.string.main_error_open_backup_output), cause)
        throw IOException(getString(R.string.main_error_open_backup_output))
    }

    private fun handleBackupOutcome(
        request: BackupRequest,
        displayName: String,
        outputStarted: Boolean,
        outcome: IoResult<Unit>,
    ) {
        if (isFinishing || isDestroyed) return
        when (outcome) {
            is IoResult.Success -> {
                progressBar.progress = 100
                val message = when (request.format) {
                    BackupFormat.IsoVolume -> {
                        val bytes = request.exportByteCount ?: request.capacityBytes
                        val size = getString(R.string.backup_size_with_bytes, ByteFormatter.format(bytes), bytes)
                        getString(
                            R.string.backup_status_iso_saved,
                            request.identity.label,
                            displayName,
                            size,
                        )
                    }
                    BackupFormat.Raw, BackupFormat.Gzip -> getString(
                        R.string.backup_status_backup_saved,
                        request.identity.label,
                        displayName,
                    )
                }
                showBackupStatus(message)
            }
            IoResult.Cancelled -> {
                val message = if (outputStarted) {
                    getString(R.string.backup_status_cancelled_incomplete, displayName)
                } else {
                    getString(R.string.backup_status_cancelled_clean)
                }
                showBackupStatus(message)
            }
            is IoResult.Failure -> {
                val error = outcome.error
                val message = when {
                    error is BackupSourceChangedException -> getString(
                        R.string.backup_error_source_changed,
                        request.identity.label,
                    )
                    outputStarted -> getString(
                        R.string.backup_error_failed_incomplete,
                        request.identity.label,
                        LastErrorReport.userMessage(error),
                        displayName,
                    )
                    else -> getString(
                        R.string.backup_error_failed_no_write,
                        request.identity.label,
                        LastErrorReport.userMessage(error),
                    )
                }
                showBackupStatus(message)
            }
        }
    }

    private fun documentDisplayName(uri: Uri, fallback: String): String {
        val queried = runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) cursor.getString(index) else null
                } else {
                    null
                }
            }
        }.getOrNull()
        return queried?.takeIf { it.isNotBlank() } ?: fallback
    }

    internal fun showBackupStatus(message: String) {
        if (isFinishing || isDestroyed) return
        setStatus(message)
        revealBackupStatus()
    }

    private fun revealStatus() {
        if (isFinishing || isDestroyed || !::statusText.isInitialized || !::mainScroll.isInitialized) return
        statusText.post {
            if (!isFinishing && !isDestroyed && statusText.isShown) {
                val bounds = android.graphics.Rect()
                statusText.getDrawingRect(bounds)
                mainScroll.offsetDescendantRectToMyCoords(statusText, bounds)
                mainScroll.scrollTo(0, (bounds.top - mainScroll.paddingTop - dp(36)).coerceAtLeast(0))
            }
        }
    }

    private fun revealBackupStatus() {
        if (isFinishing || isDestroyed || !::statusText.isInitialized || !::mainScroll.isInitialized) return
        statusText.post {
            if (!isFinishing && !isDestroyed && statusText.isShown) {
                val bounds = android.graphics.Rect()
                if (::cancelButton.isInitialized && cancelButton.isShown) {
                    cancelButton.getDrawingRect(bounds)
                    mainScroll.offsetDescendantRectToMyCoords(cancelButton, bounds)
                    mainScroll.scrollTo(0, (bounds.top - mainScroll.paddingTop - dp(8)).coerceAtLeast(0))
                } else {
                    statusText.getDrawingRect(bounds)
                    mainScroll.offsetDescendantRectToMyCoords(statusText, bounds)
                    mainScroll.scrollTo(0, (bounds.top - mainScroll.paddingTop - dp(36)).coerceAtLeast(0))
                }
            }
        }
    }

    private fun UsbMassStorageDevice.description() =
        getString(
            R.string.main_device_description,
            label,
            vidPidLabel(),
            device.deviceId,
            usbInterface.id,
            usbInterface.alternateSetting,
        )

    private fun refreshDevices() {
        val previous = selectedDevice?.target
        devices = UsbMassStorageDevice.discover(usbManager)
        val choice = selectTarget(devices.map { it.target }, explicitTarget)
        selectedDevice = devices.singleOrNull { it.target == choice }
        if (choice == null) explicitTarget = null
        if (previous != choice) rawPicker?.setSelection(0)
        if (currentOperation == null) {
            setStatus(when {
                devices.isEmpty() -> getString(R.string.main_status_no_usb_device_found)
                selectedDevice == null -> getString(R.string.main_status_choose_usb_target)
                else -> getString(R.string.main_status_selected_device, selectedDevice!!.label)
            })
        }
        renderSelection()
    }

    private fun requireSameTarget(device: UsbMassStorageDevice, generation: Int) {
        require(usbGeneration == generation && selectedDevice?.target == device.target &&
            UsbMassStorageDevice.discover(usbManager).count { it.target == device.target } == 1) {
            getString(R.string.main_error_usb_connection_changed_scan)
        }
        if (!usbManager.hasPermission(device.device)) {
            throw SecurityException(getString(R.string.main_error_usb_permission_expired))
        }
    }

    private fun chooseUsbDevice() {
        refreshDevices()
        val options = devices
        val generation = usbGeneration
        if (options.isEmpty()) return
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.main_choose_usb_device_title))
            .setItems(options.map { it.description() }.toTypedArray()) { _, which ->
                if (generation != usbGeneration) {
                    setStatus(getString(R.string.main_status_usb_connection_changed_choose_again))
                } else {
                    explicitTarget = options[which].target
                    refreshDevices()
                }
            }
            .show()
            .trackedDialog()
    }

    private fun requestSelectedUsbPermission() {
        val device = selectedDevice
        if (device == null) {
            setStatus(getString(R.string.main_no_usb_device_selected))
            return
        }
        if (usbManager.hasPermission(device.device)) {
            setStatus(getString(R.string.main_status_usb_permission_already_granted))
            renderSelection()
            return
        }

        val intent = PendingIntent.getBroadcast(
            this,
            0,
            Intent(ACTION_USB_PERMISSION).setPackage(packageName),
            if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0,
        )
        usbManager.requestPermission(device.device, intent)
        setStatus(getString(R.string.main_status_usb_permission_requested))
    }

    private fun startSelectedBootWrite() {
        when (bootMode) {
            BootMode.Image -> confirmAndWriteImage()
            BootMode.Url -> confirmAndDownloadToUsb()
            BootMode.FreeDos -> confirmAndWriteFreeDos()
        }
    }

    private fun confirmAndWriteImage() {
        val image = selectedImage
        val device = selectedDevice
        if (image == null || device == null) {
            setStatus(getString(R.string.main_status_select_image_and_device))
            return
        }
        if (!usbManager.hasPermission(device.device)) {
            requestSelectedUsbPermission()
            return
        }

        val kind = ImageClassifier.classify(image.name)
        val mode = imageWriteMode
        if (mode != IsoWriteMode.RawImage && kind != ImageKind.Iso && kind != ImageKind.WindowsIsoCandidate) {
            setStatus(
                if (mode == IsoWriteMode.WinPeFat32) getString(R.string.main_status_select_winpe_iso)
                else getString(R.string.main_status_mode_requires_windows_iso, mode.uiName()),
            )
            return
        }
        val generation = usbGeneration
        val peak = if (mode == IsoWriteMode.RawImage) peakBytes else 0
        val extended = mode == IsoWriteMode.RawImage && extendedReadback
        val largeWrites = extended && largeWriteBatch
        localizedImageSizeIssue(image.size, direct = peak == 4194304, largeWrites = largeWrites)?.let { reason ->
            setStatus(reason)
            // START can be below the status panel on small displays.
            statusText.post {
                if (!isDestroyed && statusText.isShown && statusText.text.toString() == reason) {
                    val bounds = android.graphics.Rect()
                    statusText.getDrawingRect(bounds)
                    mainScroll.offsetDescendantRectToMyCoords(statusText, bounds)
                    mainScroll.scrollTo(0, (bounds.top - mainScroll.paddingTop - dp(36)).coerceAtLeast(0))
                }
            }
            return
        }
        val extraVerify = extended || autoVerifyAfterWrite
        val message = buildString {
            appendLine(getString(R.string.main_write_confirm_overwrite, device.description(), image.name))
            if (mode == IsoWriteMode.RawImage) {
                appendLine(getString(R.string.main_write_confirm_mode, modeName(peak, extended, largeWrites)))
            }
            appendLine()
            appendLine(getString(R.string.main_write_method_selected, mode.uiName()))
            appendLine()
            append(
                when (mode) {
                    IsoWriteMode.RawImage -> if (largeWrites) {
                        getString(R.string.main_write_confirm_raw_large)
                    } else {
                        getString(R.string.main_write_confirm_raw_default)
                    }
                    IsoWriteMode.WindowsFat32 -> getString(R.string.main_write_confirm_windows_fat32)
                    IsoWriteMode.WinPeFat32 -> getString(R.string.main_write_confirm_winpe_fat32)
                    IsoWriteMode.WindowsNtfsMbr -> getString(R.string.main_write_confirm_ntfs_mbr)
                    IsoWriteMode.WindowsNtfsGpt -> getString(R.string.main_write_confirm_ntfs_gpt)
                },
            )
            if (mode == IsoWriteMode.RawImage && image.size > (1L shl 41)) {
                appendLine()
                appendLine()
                append(getString(R.string.main_write_confirm_large_lba_warning))
            }
            if (mode == IsoWriteMode.WindowsNtfsMbr || mode == IsoWriteMode.WindowsNtfsGpt) {
                appendLine()
                appendLine()
                append(getString(R.string.main_write_confirm_ntfs_boot_warning))
            }
        }

        val dialogMessage = when {
            peak == 4194304 -> message + "\n\n" +
                getString(R.string.main_write_confirm_experimental_direct)
            largeWrites -> message + "\n\n" +
                getString(R.string.main_write_confirm_experimental_large_writes)
            extended -> message + "\n\n" +
                getString(R.string.main_write_confirm_experimental_extended)
            mode == IsoWriteMode.RawImage && peak != 0 -> message + "\n\n" +
                getString(R.string.main_write_confirm_experimental_peak, peak / 1024)
            else -> message
        }

        AlertDialog.Builder(this)
            .setTitle(getString(R.string.main_write_confirm_title))
            .setMessage(dialogMessage)
            .setNegativeButton(getString(R.string.main_dialog_cancel), null)
            .setPositiveButton(getString(R.string.main_dialog_write)) { _, _ ->
                safeAction(getString(R.string.main_action_write_image)) {
                    requireSameTarget(device, generation)
                    writeImage(image, device, generation, mode, peak, extraVerify, extended, largeWrites)
                }
            }
            .show()
            .trackedDialog()
    }

    private fun writeImage(
        image: AndroidUriImageSource,
        device: UsbMassStorageDevice,
        generation: Int,
        mode: IsoWriteMode,
        peak: Int,
        extraVerify: Boolean,
        extended: Boolean,
        largeWrites: Boolean,
    ) {
        val customizations = windowsCustomizations
        runIo(getString(R.string.main_title_writing_mode, mode.uiName())) { token ->
            if (mode != IsoWriteMode.RawImage) {
                writeWindowsIso(image, device, generation, token, mode, customizations)
            } else {
                UsbDeviceOpener.open(device, peak, extended, largeWrites).useBlockDevice { blockDevice ->
                    // Compressed byte length can exceed the size on disk. Check
                    // the decoded length in the writer, before each batch.
                    WritePlan(image.name, image.size, device.label, blockDevice.sizeBytes).validateForExtraction()
                    writeRawImage(image, device, blockDevice, extraVerify, token)
                }
            }
        }
    }

    private fun writeWindowsIso(
        image: AndroidUriImageSource,
        device: UsbMassStorageDevice,
        generation: Int,
        token: CancellationToken,
        mode: IsoWriteMode,
        customizations: WindowsCustomizationOptions,
    ) {
        token.throwIfCancelled()
        image.openSeekable(contentResolver).use { source ->
            // Claiming a USB interface can detach the system driver. Validate the
            // source first and keep its file table for the selected backend.
            val backendMode = when (mode) {
                IsoWriteMode.WindowsFat32 -> WindowsInstallBackendMode.Fat32Extraction
                IsoWriteMode.WindowsNtfsMbr -> WindowsInstallBackendMode.NtfsUefiMbr
                IsoWriteMode.WindowsNtfsGpt -> WindowsInstallBackendMode.NtfsUefiGpt
                IsoWriteMode.WinPeFat32 -> WindowsInstallBackendMode.WinPeFat32
                IsoWriteMode.RawImage -> error(getString(R.string.main_error_raw_mode_no_windows_backend))
            }
            val iso = WindowsMediaIso.read(source, image.name, backendMode.requiredSupport) { plan ->
                if (mode == IsoWriteMode.WinPeFat32) return@read getString(R.string.main_error_winpe_iso)
                val missing = plan.missingWindowsFiles.joinToString("\n") { requirement ->
                    val paths = requirement.paths
                    when (requirement) {
                        WindowsInstallerRequirement.InstallImage ->
                            getString(R.string.main_windows_install_image_choice, paths[0], paths[1])
                        else -> paths.single()
                    }
                }
                getString(R.string.main_error_mode_requires_windows_iso_details, missing)
            }
            token.throwIfCancelled()
            if (
                mode == IsoWriteMode.WindowsFat32 &&
                iso.plan.requiresWimSplit &&
                !PayloadCatalog.wimSplitBridgePackaged(this)
            ) {
                throw UnsupportedOperationException(
                    getString(R.string.main_error_wim_bridge_missing),
                )
            }

            val usesNtfs = backendMode.usesNtfs
            if (usesNtfs && !PayloadCatalog.ntfsRuntimePackaged(this)) {
                throw UnsupportedOperationException(getString(R.string.main_error_ntfs_runtime_not_packaged))
            }

            val imageBuilder = if (usesNtfs) {
                val extractDir = File(filesDir, "ntfs-tools")
                SparseNtfsImageBuilder(
                    nativeLibraryDir = extractDir,
                    launcher = RealNtfsProcessLauncher.forAndroid(cacheDir),
                    toolResolver = NtfsNativeTools.prepareWindowsTools(
                        nativeLibraryDir = applicationInfo.nativeLibraryDir,
                        apkPath = applicationInfo.sourceDir,
                        extractDir = extractDir,
                        preferredAbis = Build.SUPPORTED_ABIS,
                    ),
                )
            } else {
                null
            }
            val helperImage = if (usesNtfs) {
                if (!PayloadCatalog.isPackaged(this, "uefi-ntfs")) {
                    throw UnsupportedOperationException(getString(R.string.main_error_uefi_ntfs_not_packaged))
                }
                assets.open(UEFI_NTFS_IMAGE_ASSET).use { it.readBytes() }
            } else {
                null
            }

            requireSameTarget(device, generation)
            token.throwIfCancelled()
            UsbDeviceOpener.open(device).useBlockDevice { blockDevice ->
                WritePlan(image.name, image.size, device.label, blockDevice.sizeBytes).validateForExtraction()
                WindowsIsoBackendWriter(
                    blockDevice = blockDevice,
                    mode = backendMode,
                    imageBuilder = imageBuilder,
                    helperImage = helperImage,
                    cacheDir = cacheDir,
                    wimSplitStrategy = CacheBackedWimSplitStrategy(cacheDir),
                    customizationOptions = customizations,
                ).write(iso, token) { progress ->
                    postProgress(
                        getString(
                            R.string.main_progress_windows_write,
                            mode.uiName(),
                            progress.phase.uiName(),
                            progress.percent,
                            ByteFormatter.format(progress.bytesDone),
                        ),
                        progress.percent,
                    )
                }
            }
        }
        postStatus(
            when (mode) {
                IsoWriteMode.WindowsFat32 ->
                    getString(R.string.main_status_windows_fat32_finished, image.name)
                IsoWriteMode.WinPeFat32 ->
                    getString(R.string.main_status_winpe_fat32_finished, image.name)
                IsoWriteMode.WindowsNtfsMbr ->
                    getString(R.string.main_status_windows_ntfs_mbr_finished, image.name)
                IsoWriteMode.WindowsNtfsGpt ->
                    getString(R.string.main_status_windows_ntfs_gpt_finished, image.name)
                IsoWriteMode.RawImage -> error(getString(R.string.main_error_raw_mode_no_windows_status))
            },
        )
    }

    private fun modeName(peak: Int, extended: Boolean, largeWrites: Boolean = false): String = when {
        peak == 4194304 -> getString(
            if (largeWrites) R.string.main_mode_direct_8_mib_writes_24_mib_reads
            else R.string.main_mode_direct_24_mib_reads,
        )
        largeWrites -> getString(
            if (peak == 1048576) R.string.main_mode_1_mib_usb_8_mib_writes
            else R.string.main_mode_256_kib_usb_8_mib_writes,
        )
        peak == 0 -> getString(R.string.main_mode_adaptive)
        peak == 1048576 -> getString(
            if (extended) R.string.main_mode_1_mib_usb_8_mib_reads
            else R.string.main_mode_peak_1_mib,
        )
        else -> getString(
            if (extended) R.string.main_mode_256_kib_usb_8_mib_reads
            else R.string.main_mode_peak_kib,
            peak / 1024,
        )
    }

    private fun localizedImageSize(bytes: Long): String = when (val text = ByteFormatter.imageSizeText(bytes)) {
        ByteFormatter.ImageSizeText.Unknown -> getString(R.string.sizes_unknown_size)
        is ByteFormatter.ImageSizeText.Bytes -> text.exactBytes?.let {
            getString(R.string.sizes_exact_image_size, text.formatted, it)
        } ?: text.formatted
    }

    private fun localizedImageSizeIssue(bytes: Long, direct: Boolean, largeWrites: Boolean): String? {
        val issue = ByteFormatter.imageSizeIssueDetail(bytes, direct, largeWrites) ?: return null
        val requirement = getString(
            if (issue.direct) R.string.sizes_direct_image_requirement
            else R.string.sizes_large_write_image_requirement,
            issue.minimumMebibytes,
        )
        val detail = when (issue) {
            is ByteFormatter.ImageSizeIssue.UnknownSize -> getString(R.string.sizes_provider_size_unknown)
            is ByteFormatter.ImageSizeIssue.TooSmall ->
                getString(R.string.sizes_image_missing, issue.missingBytes)
        }
        return "$requirement $detail"
    }

    private fun localizedRateSummary(rate: VerifiedRate): String {
        val confirmed = rate.confirmed() ?: return getString(R.string.sizes_rate_none_confirmed)
        return getString(
            R.string.sizes_rate_summary,
            String.format(java.util.Locale.US, "%.2f", confirmed.mibPerSecond),
            String.format(java.util.Locale.US, "%.2f", confirmed.elapsedNanos / 1.0e9),
            confirmed.bytes,
        )
    }

    private fun localizedRateOverall(rate: VerifiedRate, now: Long): String {
        val overall = rate.overallDetails(now)
        return getString(
            R.string.sizes_rate_overall,
            String.format(java.util.Locale.US, "%.2f", overall.durationNanos / 1.0e9),
            String.format(java.util.Locale.US, "%.2f", overall.mibPerSecond),
        )
    }

    private fun writeRawImage(
        image: AndroidUriImageSource,
        device: UsbMassStorageDevice,
        usb: UsbScsiBlockDevice,
        extraVerify: Boolean,
        token: CancellationToken,
    ) {
        val writer = RawImageWriter(
            usb.rawTarget(image.size), usb.verifiedWriteLimit,
            localFile = if (usb.peak == 4194304) image::permitsLocalScan else null,
        )
        val label = modeName(usb.peak, usb.extendedReadback, usb.verifiedWriteLimit == 8388608)
        val rate = VerifiedRate(System.nanoTime())
        var outcome = getString(R.string.main_outcome_interrupted)
        var total = ""
        var stage = getString(R.string.main_stage_writing)
        try {
            val result = writer.writeAndVerify(
                openStream = { image.open(contentResolver) },
                rawLength = image.size,
                autoVerify = extraVerify,
                cancellationToken = token,
            ) { progress ->
                if (progress.phase == Progress.Phase.Writing || progress.phase == Progress.Phase.Finished) {
                    rate.update(progress.bytesDone, System.nanoTime())
                }
                val secondPass = progress.phase == Progress.Phase.Verifying
                if (secondPass) stage = getString(R.string.main_stage_second_verification)
                val done = if (progress.bytesTotal > 0) {
                    getString(R.string.main_progress_percent, progress.percent)
                } else {
                    ByteFormatter.format(progress.bytesDone)
                }
                val percent = when {
                    !extraVerify -> progress.percent
                    secondPass -> 50 + progress.percent / 2
                    progress.phase == Progress.Phase.Finished -> 50
                    else -> progress.percent / 2
                }
                postProgress(
                    getString(R.string.main_progress_raw_write, label, stage, done, this@MainActivity.localizedRateSummary(rate)),
                    percent,
                )
                if (extraVerify && progress.phase == Progress.Phase.Finished) {
                    stage = getString(R.string.main_stage_second_verification)
                }
            }
            if (result != null && !result.matched) {
                val offset = checkNotNull(result.mismatchOffset)
                throw io.github.gplaider.libusboid.ReadbackMismatchException(offset, offset / usb.blockSize)
            }
            outcome = getString(
                if (extraVerify) R.string.main_outcome_passed_full
                else R.string.main_outcome_passed_batch,
            )
            if (extraVerify) total = "\n${this@MainActivity.localizedRateOverall(rate, System.nanoTime())}"
            postStatus(
                getString(
                    R.string.main_status_raw_result,
                    label,
                    outcome,
                    this@MainActivity.localizedRateSummary(rate),
                    total,
                    usb.sourceObservation(),
                ),
            )
        } catch (error: Throwable) {
            outcome = getString(R.string.main_outcome_stage_failure, stage, UsbReports.failure(error))
            throw error
        } finally {
            UsbReports.save(this, device, getString(
                R.string.main_report_raw_log,
                label,
                outcome,
                this@MainActivity.localizedRateSummary(rate),
                total,
                usb.blockSize,
                usb.outLimit / 1024,
                usb.inLimit / 1024,
                usb.sourceObservation(),
            ))
        }
    }

    private fun confirmReadCheck() {
        val device = selectedDevice ?: return setStatus(getString(R.string.main_status_select_usb_device_first))
        if (!usbManager.hasPermission(device.device)) return requestSelectedUsbPermission()
        val generation = usbGeneration
        val maximum = if (Build.VERSION.SDK_INT >= 28) 1048576 else 16384
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.main_read_check_title))
            .setMessage(getString(
                if (maximum >= 262144) R.string.main_read_check_message_with_compare
                else R.string.main_read_check_message_basic,
                device.description(),
            ))
            .setNegativeButton(getString(R.string.main_dialog_cancel), null)
            .setPositiveButton(getString(R.string.main_dialog_read_only)) { _, _ ->
                safeAction(getString(R.string.main_action_read_check)) {
                    requireSameTarget(device, generation)
                    runReadCheck(device, maximum)
                }
            }
            .apply {
                if (maximum >= 262144) setNeutralButton(getString(R.string.main_dialog_compare)) { _, _ ->
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle(getString(R.string.main_compare_title))
                        .setItems(arrayOf(
                            getString(R.string.main_compare_item_sync_queue_256_kib),
                            getString(R.string.main_compare_item_sync_queue_1_mib),
                            getString(R.string.main_compare_item_8_vs_2_mib_1_mib_usb),
                            getString(R.string.main_compare_item_8_vs_2_mib_256_kib_usb),
                            getString(R.string.main_compare_item_direct),
                        )) { _, choice ->
                            safeAction(getString(R.string.main_action_compare_readback)) {
                                requireSameTarget(device, generation)
                                if (choice == 4) runDirectReadCheck(device)
                                else if (choice >= 2) runExtendedReadCheck(device, if (choice == 2) 1048576 else 262144)
                                else runReadbackComparison(device, if (choice == 0) 262144 else 1048576)
                            }
                        }
                        .setNegativeButton(getString(R.string.main_dialog_cancel), null)
                        .show()
                        .trackedDialog()
                }
            }.show().trackedDialog()
    }

    private fun runDirectReadCheck(device: UsbMassStorageDevice) {
        runIo(getString(R.string.main_title_checking_direct_reads)) { token ->
            val label = getString(R.string.main_label_read_only_direct)
            try {
                val cap = UsbEngine.openPagedReadOnly(device).use { disk ->
                    disk.checkPagedReads { done ->
                        token.throwIfCancelled()
                        val stage = when {
                            done < 24 -> getString(R.string.main_stage_direct_reference_reads)
                            done < 48 -> getString(R.string.main_stage_direct_8_mib_reads)
                            else -> getString(R.string.main_stage_direct_24_mib_read)
                        }
                        postProgress(getString(R.string.main_progress_direct_stage, stage, done), done * 100 / 72)
                    }
                    disk.streamInBytes / 1024
                }
                token.throwIfCancelled()
                val report = getString(R.string.main_report_direct_read, label, cap)
                UsbReports.save(this, device, report)
                postStatus(report)
            } catch (error: Throwable) {
                UsbReports.save(this, device, getString(R.string.main_report_failure, label, UsbReports.failure(error)))
                throw error
            }
        }
    }

    private fun runExtendedReadCheck(device: UsbMassStorageDevice, cap: Int) {
        runIo(getString(R.string.main_title_checking_8_mib_reads)) { token ->
            val label = getString(
                if (cap == 1048576) R.string.main_label_read_only_1_mib_usb
                else R.string.main_label_read_only_256_kib_usb,
            )
            try {
                val timing = UsbEngine.openExtendedReadback(device, adaptive = false, bytes = cap).use { disk ->
                    disk.compareReadSizes { path: ReadSizePath, completed: Int, total: Int ->
                        token.throwIfCancelled()
                        val stage = when (path) {
                            ReadSizePath.REFERENCE -> getString(R.string.main_stage_reference)
                            ReadSizePath.FOUR_SHORT -> getString(R.string.main_stage_four_2_mib_reads)
                            ReadSizePath.ONE_LONG -> getString(R.string.main_stage_one_8_mib_read)
                        }
                        val step: Int = completed + 1
                        postProgress(
                            getString(R.string.main_progress_step, stage, step, total),
                            completed * 100 / total,
                        )
                    }
                }
                token.throwIfCancelled()
                val lines = getString(
                    R.string.main_report_extended_timing,
                    String.format(java.util.Locale.US, "%.2f", timing.fourShort.mebibytesPerSecond),
                    String.format(java.util.Locale.US, "%.2f", timing.oneLong.mebibytesPerSecond),
                    String.format(java.util.Locale.US, "%.2f", timing.pairedSpeedup),
                    timing.longWins,
                    timing.oneLong.rounds,
                )
                val report = getString(R.string.main_report_extended, label, lines)
                UsbReports.save(this, device, report)
                postStatus(report)
            } catch (error: Throwable) {
                UsbReports.save(this, device, getString(R.string.main_report_failure, label, UsbReports.failure(error)))
                throw error
            }
        }
    }

    private fun runReadbackComparison(device: UsbMassStorageDevice, bytes: Int) {
        runIo(getString(R.string.main_title_compare_readback)) { token ->
            var stage = getString(R.string.main_stage_opening)
            val label = getString(R.string.main_label_read_only_kib, bytes / 1024)
            try {
                val timing = UsbEngine.openGroupedStream(device, bytes).use { disk ->
                    disk.compareReadbackPaths { path: ReadbackPath, completed: Int, total: Int ->
                        token.throwIfCancelled()
                        stage = when (path) {
                            ReadbackPath.REFERENCE -> getString(R.string.main_stage_reference)
                            ReadbackPath.SYNCHRONOUS -> getString(R.string.main_stage_sync)
                            ReadbackPath.QUEUED -> getString(R.string.main_stage_queue)
                        }
                        val step: Int = completed + 1
                        postProgress(
                            getString(R.string.main_progress_comparing_reads, stage, step, total),
                            completed * 100 / total,
                        )
                    }
                }
                token.throwIfCancelled()
                val lines = getString(
                    R.string.main_report_comparison_timing,
                    String.format(java.util.Locale.US, "%.2f", timing.synchronous.mebibytesPerSecond),
                    String.format(java.util.Locale.US, "%.2f", timing.queued.mebibytesPerSecond),
                    String.format(java.util.Locale.US, "%.2f", timing.pairedSpeedup),
                    timing.queuedWins,
                    timing.queued.rounds,
                )
                val report = getString(R.string.main_report_comparison, label, lines)
                UsbReports.save(this, device, report)
                postStatus(getString(R.string.main_status_with_writes_untested, report))
            } catch (error: Throwable) {
                UsbReports.save(
                    this,
                    device,
                    getString(R.string.main_report_stage_failure, label, stage, UsbReports.failure(error)),
                )
                throw error
            }
        }
    }

    private fun runReadCheck(device: UsbMassStorageDevice, maximum: Int) {
        runIo(getString(R.string.main_action_read_check)) { token ->
            var stage = getString(R.string.main_stage_opening)
            try {
                val measurements = UsbEngine
                    .compareReadRequests(device, maximum) { bytes: Int, completed: Int, total: Int ->
                        token.throwIfCancelled()
                        stage = if (bytes == 0) {
                            getString(R.string.main_stage_reference)
                        } else {
                            getString(R.string.main_size_kib, bytes / 1024)
                        }
                        val step: Int = completed + 1
                        postProgress(
                            getString(R.string.main_progress_checking_reads, stage, step, total),
                            completed * 100 / total,
                        )
                    }
                token.throwIfCancelled()
                val lines = measurements.joinToString("\n") {
                    getString(
                        R.string.main_report_read_line,
                        it.requestBytes / 1024,
                        String.format(java.util.Locale.US, "%.2f", it.mebibytesPerSecond),
                    )
                }
                val report = getString(R.string.main_report_read_check, measurements.first().rounds, lines)
                UsbReports.save(this, device, report)
                postStatus(getString(R.string.main_status_with_writes_untested, report))
            } catch (error: Throwable) {
                UsbReports.save(
                    this,
                    device,
                    getString(R.string.main_report_read_failure, stage, UsbReports.failure(error)),
                )
                throw error
            }
        }
    }

    private fun showUsbReports() {
        val text = UsbReports.history(this)
        if (text.isEmpty()) {
            return showMessage(
                getString(R.string.main_results_title),
                getString(R.string.main_results_empty),
            )
        }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.main_results_title_local))
            .setMessage(text)
            .setPositiveButton(getString(R.string.main_dialog_close), null)
            .setNeutralButton(getString(R.string.main_dialog_copy)) { _, _ ->
                getSystemService(android.content.ClipboardManager::class.java)
                    .setPrimaryClip(android.content.ClipData.newPlainText(getString(R.string.main_clipboard_label), text))
                setStatus(getString(R.string.main_status_copied_results))
            }
            .setNegativeButton(getString(R.string.main_dialog_clear)) { _, _ -> UsbReports.clear(this) }
            .show()
            .trackedDialog()
    }

    private fun verifySelectedImage() {
        val image = selectedImage
        val device = selectedDevice
        if (image == null || device == null) {
            setStatus(getString(R.string.main_status_select_image_and_device))
            return
        }
        if (!usbManager.hasPermission(device.device)) {
            requestSelectedUsbPermission()
            return
        }

        val mode = imageWriteMode
        val kind = ImageClassifier.classify(image.name)
        if (mode != IsoWriteMode.RawImage && kind != ImageKind.Iso && kind != ImageKind.WindowsIsoCandidate) {
            setStatus(
                if (mode == IsoWriteMode.WinPeFat32) getString(R.string.main_status_select_winpe_iso)
                else getString(R.string.main_status_mode_structural_requires_windows_iso, mode.uiName()),
            )
            return
        }

        val title = when (mode.verificationKind) {
            VerificationKind.RawBytes -> getString(R.string.main_title_verifying_raw_bytes)
            VerificationKind.WindowsStructure -> getString(R.string.main_title_verifying_windows_structure)
        }
        val peak = if (mode.verificationKind == VerificationKind.RawBytes) peakBytes else 0
        val extended = mode.verificationKind == VerificationKind.RawBytes && extendedReadback
        runIo(title) { token ->
            UsbDeviceOpener.open(device, peak, extended).useBlockDevice { blockDevice ->
                when (mode.verificationKind) {
                    VerificationKind.RawBytes -> {
                        WritePlan(image.name, image.size, device.label, blockDevice.sizeBytes).validateForExtraction()
                        val label = modeName(peak, extended)
                        val rate = VerifiedRate(System.nanoTime())
                        val result = image.open(contentResolver).use { input ->
                            blockDevice.rawVerifier().verifyPossiblyCompressed(input, image.size, token) { progress ->
                                val amount = ByteFormatter.format(progress.bytesDone)
                                val done = if (progress.bytesTotal > 0) {
                                    getString(R.string.main_progress_percent_amount, progress.percent, amount)
                                } else {
                                    amount
                                }
                                postProgress(getString(R.string.main_progress_verifying, label, done), progress.percent)
                            }
                        }
                        val outcome = if (result.matched) {
                            rate.update(result.checkedBytes, System.nanoTime())
                            this@MainActivity.getString(
                                R.string.main_outcome_matched,
                                this@MainActivity.localizedRateSummary(rate),
                            )
                        } else {
                            val offset = checkNotNull(result.mismatchOffset)
                            getString(R.string.main_outcome_mismatch, offset, offset / blockDevice.blockSize)
                        }
                        val report = getString(R.string.main_report_verify, label, outcome)
                        UsbReports.save(this, device, report)
                        postStatus(report)
                    }
                    VerificationKind.WindowsStructure -> {
                        token.throwIfCancelled()
                        val inspection = BootMediaInspector(blockDevice).inspect()
                        token.throwIfCancelled()
                        postStatus(windowsStructuralVerificationMessage(mode, inspection, blockDevice, token))
                    }
                }
            }
        }
    }

    private fun windowsStructuralVerificationMessage(
        mode: IsoWriteMode,
        inspection: io.github.rufid.core.BootMediaInspection,
        blockDevice: SeekableBlockDevice,
        token: CancellationToken,
    ): String {
        check(inspection.hasMbrSignature) { getString(R.string.main_error_windows_no_mbr) }
        return when (mode) {
            IsoWriteMode.WinPeFat32 -> {
                check(WinPeFat32Verifier.matches(blockDevice, inspection, token)) {
                    getString(R.string.main_error_winpe_layout)
                }
                getString(R.string.main_verify_winpe_fat32_success)
            }
            IsoWriteMode.WindowsFat32 -> {
                check(inspection.bootSector.fileSystem.orEmpty().uppercase().startsWith("FAT")) {
                    getString(
                        R.string.main_error_windows_fat32_found,
                        inspection.bootSector.fileSystem ?: getString(R.string.main_unknown_filesystem),
                    )
                }
                getString(R.string.main_verify_windows_fat32_success)
            }
            IsoWriteMode.WindowsNtfsMbr -> {
                check(inspection.looksLikeNtfsVolume) {
                    getString(R.string.main_error_ntfs_mbr_no_ntfs_vbr)
                }
                check(!inspection.hasGptSignature) {
                    getString(R.string.main_error_ntfs_mbr_found_gpt)
                }
                check(inspection.partitions.any { it.typeHex == "0x07" }) {
                    getString(R.string.main_error_ntfs_mbr_no_data)
                }
                check(inspection.partitions.any { it.typeHex == "0xEF" }) {
                    getString(R.string.main_error_ntfs_mbr_no_helper)
                }
                getString(R.string.main_verify_windows_ntfs_mbr_success)
            }
            IsoWriteMode.WindowsNtfsGpt -> {
                check(inspection.looksLikeNtfsVolume) {
                    getString(R.string.main_error_ntfs_gpt_no_ntfs_vbr)
                }
                check(inspection.hasGptSignature && inspection.gptPartitionCount >= 2) {
                    getString(R.string.main_error_ntfs_gpt_no_layout)
                }
                getString(R.string.main_verify_windows_ntfs_gpt_success)
            }
            IsoWriteMode.RawImage -> error(getString(R.string.main_error_raw_mode_byte_verification))
        }
    }

    private fun runReadBenchmark() {
        val device = selectedDevice
        if (device == null) {
            setStatus(getString(R.string.main_status_select_usb_device_first))
            return
        }
        if (!usbManager.hasPermission(device.device)) {
            requestSelectedUsbPermission()
            return
        }

        runIo(getString(R.string.main_action_read_benchmark)) { token ->
            UsbDeviceOpener.open(device).useBlockDevice { blockDevice ->
                val result = ReadBenchmark(blockDevice).run(cancellationToken = token) { progress ->
                    postProgress(getString(R.string.main_progress_benchmark, progress.percent), progress.percent)
                }
                val speed = ByteFormatter.format(result.bytesPerSecond)
                postStatus(getString(R.string.main_status_read_benchmark, speed, ByteFormatter.format(result.bytesRead)))
            }
        }
    }

    private fun confirmAndDownloadToUsb() {
        val device = selectedDevice
        val url = urlInput.text?.toString()?.trim().orEmpty()
        if (device == null || url.isBlank()) {
            setStatus(getString(R.string.main_status_select_device_and_url))
            return
        }
        val checksum = try {
            DirectDownloadWriter.normalizeSha256(checksumInput.text?.toString())
        } catch (_: IllegalArgumentException) {
            setStatus(getString(R.string.catalog_error_invalid_sha256))
            return
        }
        if (!usbManager.hasPermission(device.device)) {
            requestSelectedUsbPermission()
            return
        }

        val message = buildString {
            append(getString(R.string.main_download_confirm_message, device.label))
            appendLine()
            appendLine()
            append(
                if (checksum != null) {
                    getString(R.string.catalog_download_confirm_sha_verify)
                } else {
                    getString(R.string.catalog_download_confirm_sha_missing)
                },
            )
        }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.main_download_confirm_title))
            .setMessage(message)
            .setNegativeButton(getString(R.string.main_dialog_cancel), null)
            .setPositiveButton(getString(R.string.main_dialog_download)) { _, _ ->
                safeAction(getString(R.string.main_action_download_url_to_usb)) {
                    downloadToUsb(url, checksum, device)
                }
            }
            .show()
            .trackedDialog()
    }

    private fun downloadToUsb(url: String, expectedSha256: String?, device: UsbMassStorageDevice) {
        val htmlLandingPageMessage = getString(R.string.catalog_error_html_landing_page)
        runIo(getString(R.string.main_title_direct_download)) { token ->
            UsbDeviceOpener.open(device).useBlockDevice { blockDevice ->
                try {
                    DirectDownloadWriter(blockDevice).write(url, expectedSha256, token) { progress ->
                        postProgress(
                            getString(
                                R.string.main_progress_download_write,
                                progress.percent,
                                ByteFormatter.format(progress.bytesDone),
                            ),
                            progress.percent,
                        )
                    }
                } catch (error: HtmlLandingPageException) {
                    throw IOException(htmlLandingPageMessage, error)
                }
            }
        }
    }

    private fun showUsbDiagnostics() {
        val device = selectedDevice
        if (device == null) {
            setStatus(getString(R.string.main_status_select_usb_device_first))
            return
        }
        if (!usbManager.hasPermission(device.device)) {
            requestSelectedUsbPermission()
            return
        }

        runIo(getString(R.string.main_title_usb_diagnostics)) {
            UsbDeviceOpener.open(device).useBlockDevice { blockDevice ->
                val message = buildString {
                    appendLine(getString(R.string.main_diag_label, device.label))
                    appendLine(getString(R.string.main_diag_vid_pid, device.vidPidLabel()))
                    appendLine(getString(R.string.main_diag_android_usb_device, device.device.deviceName))
                    appendLine(getString(R.string.main_diag_block_size, blockDevice.blockSize))
                    appendLine(
                        getString(
                            R.string.main_diag_capacity,
                            ByteFormatter.format(blockDevice.sizeBytes),
                            blockDevice.sizeBytes,
                        ),
                    )
                    appendLine(getString(R.string.main_diag_interfaces, device.device.interfaceCount))
                }
                main.post { showMessage(getString(R.string.main_title_usb_diagnostics), message) }
            }
        }
    }

    private fun runSafeCapacityProbe() {
        val device = selectedDevice
        if (device == null) {
            setStatus(getString(R.string.main_status_select_usb_device_first))
            return
        }
        if (!usbManager.hasPermission(device.device)) {
            requestSelectedUsbPermission()
            return
        }

        runIo(getString(R.string.main_title_safe_capacity_probe)) { token ->
            UsbDeviceOpener.open(device).useBlockDevice { blockDevice ->
                val result = CapacityProbe(blockDevice).run(token) { progress ->
                    postProgress(getString(R.string.main_progress_capacity_probe, progress.percent), progress.percent)
                }
                val message = buildString {
                    appendLine(getString(R.string.main_capacity_not_destructive))
                    appendLine(getString(R.string.main_capacity_line, ByteFormatter.format(blockDevice.sizeBytes)))
                    appendLine(getString(R.string.main_capacity_sampled_bytes, ByteFormatter.format(result.checkedBytes)))
                    result.samples.forEach { sample ->
                        appendLine(
                            getString(
                                R.string.main_capacity_offset_crc,
                                ByteFormatter.format(sample.byteOffset),
                                sample.crc32.toHex8(),
                            ),
                        )
                    }
                }
                main.post { showMessage(getString(R.string.main_title_safe_capacity_probe), message) }
            }
        }
    }

    private fun previewPartitionPlan() {
        val device = selectedDevice
        if (device == null) {
            setStatus(getString(R.string.main_status_select_usb_device_first))
            return
        }
        if (!usbManager.hasPermission(device.device)) {
            requestSelectedUsbPermission()
            return
        }

        runIo(getString(R.string.main_title_partition_preview)) {
            UsbDeviceOpener.open(device).useBlockDevice { blockDevice ->
                val startSector = 2048L
                val sectorCount = (blockDevice.sizeBytes / blockDevice.blockSize) - startSector
                val fat32Plan = PartitionPlan(
                    tableType = PartitionTableType.Mbr,
                    fileSystemType = FileSystemType.Fat32,
                    bootPayloadKind = BootPayloadKind.None,
                    startSector = startSector,
                    sectorCount = sectorCount,
                    sectorSize = blockDevice.blockSize,
                )
                val exFatPlan = fat32Plan.copy(fileSystemType = FileSystemType.ExFat)
                fat32Plan.validate(blockDevice.sizeBytes)
                exFatPlan.validate(blockDevice.sizeBytes)
                val volumeLabel = RecoveryVolumeLabel.fromDeviceLabel(device.label)
                val mbr = MbrTable(fat32Plan).toBytes()
                val fat32 = Fat32VolumeBuilder(fat32Plan).layout()
                val exFat = ExFatVolumeBuilder(exFatPlan).layout()
                val message = buildString {
                    appendLine(getString(R.string.main_partition_preview_only))
                    appendLine(getString(R.string.main_line_target, device.label))
                    appendLine(getString(R.string.main_diag_vid_pid, device.vidPidLabel()))
                    appendLine(getString(R.string.main_capacity_line, ByteFormatter.format(blockDevice.sizeBytes)))
                    appendLine(getString(R.string.main_line_table, fat32Plan.tableType.uiName()))
                    appendLine(getString(R.string.main_partition_fs_targets))
                    appendLine(getString(R.string.main_line_volume_label, volumeLabel))
                    appendLine(getString(R.string.main_partition_start_sector, fat32Plan.startSector))
                    appendLine(getString(R.string.main_partition_sector_count, fat32Plan.sectorCount))
                    appendLine(
                        getString(
                            R.string.main_partition_fat32_cluster_size,
                            ByteFormatter.format(fat32.clusterSizeBytes),
                        ),
                    )
                    appendLine(getString(R.string.main_partition_fat32_clusters, fat32.clusterCount))
                    appendLine(getString(R.string.main_partition_fat32_sectors_per_fat, fat32.sectorsPerFat))
                    appendLine(
                        getString(
                            R.string.main_partition_exfat_cluster_size,
                            ByteFormatter.format(exFat.clusterSizeBytes),
                        ),
                    )
                    appendLine(getString(R.string.main_partition_exfat_clusters, exFat.clusterCount))
                    appendLine(getString(R.string.main_partition_exfat_fat_sectors, exFat.fatLength))
                    appendLine(getString(R.string.main_partition_generated_mbr_bytes, mbr.size))
                }
                main.post { showMessage(getString(R.string.main_title_partition_plan), message) }
            }
        }
    }

    private fun prepareUsbReinitialize(fileSystemType: FileSystemType) {
        val device = selectedDevice
        if (device == null) {
            setStatus(getString(R.string.main_status_select_usb_device_first))
            return
        }
        if (!usbManager.hasPermission(device.device)) {
            requestSelectedUsbPermission()
            return
        }

        runIo(getString(R.string.main_title_preparing_usb_recovery)) {
            UsbDeviceOpener.open(device).useBlockDevice { blockDevice ->
                val plan = UsbRecoveryPlanner.create(blockDevice.sizeBytes, blockDevice.blockSize, fileSystemType)
                main.post { showReinitializePlan(device, plan) }
            }
        }
    }

    private fun showReinitializePlan(device: UsbMassStorageDevice, plan: UsbRecoveryPlan) {
        val fileSystemName = plan.partitionPlan.fileSystemType.uiName()
        val volumeLabel = RecoveryVolumeLabel.fromDeviceLabel(device.label)
        val confirmation = EditText(this).apply {
            hint = getString(R.string.main_confirm_type_r_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
        }
        val message = buildString {
            appendLine(getString(R.string.main_reinit_destructive_intro, fileSystemName))
            appendLine()
            appendLine(getString(R.string.main_line_target, device.label))
            appendLine(getString(R.string.main_diag_vid_pid, device.vidPidLabel()))
            appendLine(
                getString(
                    R.string.main_diag_capacity,
                    ByteFormatter.format(plan.deviceSizeBytes),
                    plan.deviceSizeBytes,
                ),
            )
            appendLine(getString(R.string.main_diag_block_size, plan.blockSize))
            appendLine()
            appendLine(getString(R.string.main_reinit_plan_header))
            appendLine(getString(R.string.main_reinit_step1))
            appendLine(getString(R.string.main_reinit_step2, fileSystemName))
            appendLine(getString(R.string.main_reinit_step3, fileSystemName, volumeLabel))
            appendLine(
                getString(
                    R.string.main_reinit_step4,
                    recoveryVerificationText(this@MainActivity, plan.partitionPlan.fileSystemType),
                ),
            )
            appendLine()
            appendLine(getString(R.string.main_reinit_not_secure_erase))
            appendLine(getString(R.string.main_reinit_internal_storage_not_used))
            appendLine()
            appendLine(getString(R.string.main_reinit_type_r_to_continue))
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle(getString(R.string.main_reinit_title, fileSystemName))
            .setMessage(message)
            .setView(confirmation)
            .setNegativeButton(getString(R.string.main_dialog_cancel), null)
            .setPositiveButton(getString(R.string.main_dialog_reinitialize), null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val typed = confirmation.text?.toString()?.trim().orEmpty()
                if (!ReinitializeConfirmation.accepts(typed)) {
                    confirmation.error = getString(R.string.main_reinit_type_r_to_continue)
                    return@setOnClickListener
                }
                dialog.dismiss()
                safeAction(getString(R.string.main_action_reinitialize_usb, fileSystemName)) {
                    reinitializeUsb(device, plan.partitionPlan.fileSystemType)
                }
            }
        }
        dialog.show()
        dialog.trackedDialog()
    }

    private fun reinitializeUsb(device: UsbMassStorageDevice, fileSystemType: FileSystemType) {
        val fileSystemName = fileSystemType.uiName()
        val volumeLabel = RecoveryVolumeLabel.fromDeviceLabel(device.label)
        runIo(getString(R.string.main_title_reinitializing_usb, fileSystemName)) { token ->
            UsbDeviceOpener.open(device).useBlockDevice { blockDevice ->
                val plan = UsbRecoveryPlanner.create(blockDevice.sizeBytes, blockDevice.blockSize, fileSystemType)
                UsbRecoveryFormatter(blockDevice).reinitialize(
                    plan = plan,
                    label = volumeLabel,
                    cancellationToken = token,
                ) { progress ->
                    postProgress(
                        getString(
                            R.string.main_progress_reinitializing,
                            fileSystemName,
                            progress.percent,
                            progress.phase.uiName(),
                        ),
                        progress.percent,
                    )
                }
                val inspection = BootMediaInspector(blockDevice).inspect()
                val message = buildRecoverySuccessMessage(device, plan, inspection)
                postStatus(getString(R.string.main_status_usb_reinitialized, fileSystemName, device.label))
                main.post { showRecoverySuccessDialog(message) }
            }
        }
    }

    private fun buildRecoverySuccessMessage(
        device: UsbMassStorageDevice,
        plan: UsbRecoveryPlan,
        inspection: io.github.rufid.core.BootMediaInspection,
    ): String {
        val fileSystemName = plan.partitionPlan.fileSystemType.uiName()
        return buildString {
            appendLine(getString(R.string.main_recovery_completed))
            appendLine()
            appendLine(getString(R.string.main_line_target, device.label))
            appendLine(getString(R.string.main_diag_vid_pid, device.vidPidLabel()))
            appendLine(getString(R.string.main_capacity_line, ByteFormatter.format(plan.deviceSizeBytes)))
            appendLine(
                getString(
                    R.string.main_recovery_partition_start,
                    fileSystemName,
                    plan.partitionPlan.startSector,
                ),
            )
            appendLine(
                getString(
                    R.string.main_recovery_partition_size,
                    fileSystemName,
                    ByteFormatter.format(plan.partitionSizeBytes),
                ),
            )
            appendLine(
                getString(
                    R.string.main_recovery_post_write_verified,
                    recoveryVerifiedMetadata(this@MainActivity, plan.partitionPlan.fileSystemType),
                ),
            )
            appendLine()
            appendLine(getString(R.string.main_recovery_inspection_header))
            appendLine(
                getString(
                    if (inspection.hasMbrSignature) R.string.main_inspection_mbr_signature_present
                    else R.string.main_inspection_mbr_signature_missing,
                ),
            )
            appendLine(
                getString(
                    R.string.main_inspection_file_system,
                    inspection.bootSector.fileSystem ?: getString(R.string.main_value_unknown),
                ),
            )
            appendLine(
                getString(
                    R.string.main_line_volume_label,
                    inspection.bootSector.volumeLabel ?: getString(R.string.main_value_unknown),
                ),
            )
            appendLine()
            appendLine(getString(R.string.main_recovery_not_secure_erase))
        }
    }

    private fun showRecoverySuccessDialog(message: String) {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.main_recovery_finished_title))
            .setMessage(message)
            .setNegativeButton(getString(R.string.main_dialog_ok), null)
            .setNeutralButton(getString(R.string.main_dialog_inspect_usb)) { _, _ -> inspectBootMedia() }
            .setPositiveButton(getString(R.string.main_action_read_benchmark)) { _, _ -> runReadBenchmark() }
            .show()
            .trackedDialog()
    }

    private fun previewWindowsHelper() {
        val image = selectedImage
        if (image == null) {
            setStatus(getString(R.string.main_status_select_windows_iso_candidate))
            return
        }
        val plan = WindowsIsoPlan(
            installWimSize = null,
            targetFileSystemAllowsLargeFiles = false,
        )
        val installWimSize = plan.installWimSize
        val summary = when {
            installWimSize == null -> getString(R.string.main_windows_plan_no_wim_size)
            plan.needsWimSplit -> getString(
                R.string.main_windows_plan_wim_must_split,
                ByteFormatter.format(installWimSize),
            )
            else -> getString(
                R.string.main_windows_plan_wim_no_split,
                ByteFormatter.format(installWimSize),
            )
        }
        val message = buildString {
            appendLine(getString(R.string.main_line_image, image.name))
            appendLine(getString(R.string.main_windows_detected_kind, ImageClassifier.classify(image.name).uiName()))
            appendLine(summary)
            appendLine(
                getString(
                    if (PayloadCatalog.wimSplitBridgePackaged(this@MainActivity)) {
                        R.string.main_windows_wim_bridge_ready
                    } else {
                        R.string.main_windows_wim_bridge_unavailable
                    },
                ),
            )
        }
        showMessage(getString(R.string.main_title_windows_iso_helper), message)
    }

    private fun previewArchivePlan() {
        val image = selectedImage
        if (image == null) {
            setStatus(getString(R.string.main_status_select_archive_or_image))
            return
        }
        val kind = ArchivePlan.classify(image.name)
        val planMessage = when (kind) {
            ArchiveKind.Zip -> getString(R.string.main_archive_zip_plan)
            ArchiveKind.Unknown -> getString(R.string.main_archive_unknown)
            else -> getString(R.string.main_archive_unsupported_plan, kind.uiName())
        }
        showMessage(
            getString(R.string.main_title_archive_extraction),
            getString(R.string.main_archive_plan_message, image.name, kind.uiName(), planMessage),
        )
    }

    private fun showTools() {
        val labels = arrayOf(
            getString(R.string.main_action_backup_usb_to_image),
            getString(R.string.main_action_inspect_usb_media),
            getString(R.string.main_action_reinitialize_fat32),
            getString(R.string.main_action_reinitialize_exfat),
            getString(R.string.main_action_read_benchmark),
            getString(R.string.main_title_usb_diagnostics),
            getString(R.string.main_title_safe_capacity_probe),
            getString(R.string.main_tool_format_plan_preview),
            getString(R.string.main_title_windows_iso_helper),
            getString(R.string.main_tool_archive_plan),
            getString(R.string.main_action_extract_archive),
            getString(R.string.main_action_write_uefi_ntfs_layout),
            getString(R.string.main_title_payload_status),
            getString(R.string.main_title_last_error_report),
        )
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.main_tools_title))
            .setItems(labels) { _, which ->
                safeAction(labels[which]) {
                    when (which) {
                        0 -> pickBackupOutput()
                        1 -> inspectBootMedia()
                        2 -> prepareUsbReinitialize(FileSystemType.Fat32)
                        3 -> prepareUsbReinitialize(FileSystemType.ExFat)
                        4 -> runReadBenchmark()
                        5 -> showUsbDiagnostics()
                        6 -> runSafeCapacityProbe()
                        7 -> previewPartitionPlan()
                        8 -> previewWindowsHelper()
                        9 -> previewArchivePlan()
                        10 -> pickZipExtractTree()
                        11 -> confirmAndWriteUefiNtfsHelper()
                        12 -> showPayloadStatus()
                        13 -> showLastErrorReport()
                    }
                }
            }
            .show()
            .trackedDialog()
    }

    private fun inspectBootMedia() {
        val device = selectedDevice
        if (device == null) {
            setStatus(getString(R.string.main_status_select_usb_device_first))
            return
        }
        if (!usbManager.hasPermission(device.device)) {
            requestSelectedUsbPermission()
            return
        }

        runIo(getString(R.string.main_title_inspecting_boot_media)) {
            UsbDeviceOpener.open(device).useBlockDevice { blockDevice ->
                val inspection = BootMediaInspector(blockDevice).inspect()
                val message = buildString {
                    appendLine(getString(R.string.main_inspect_read_only))
                    appendLine(getString(R.string.main_inspect_device, device.label))
                    appendLine(getString(R.string.main_diag_vid_pid, device.vidPidLabel()))
                    appendLine(getString(R.string.main_diag_android_usb_device, device.device.deviceName))
                    appendLine(
                        getString(
                            R.string.main_diag_capacity,
                            ByteFormatter.format(inspection.sizeBytes),
                            inspection.sizeBytes,
                        ),
                    )
                    appendLine(getString(R.string.main_diag_block_size, inspection.blockSize))
                    appendLine(
                        getString(
                            if (inspection.hasMbrSignature) R.string.main_inspection_mbr_signature_present
                            else R.string.main_inspection_mbr_signature_missing,
                        ),
                    )
                    if (inspection.partitions.isEmpty()) {
                        appendLine(getString(R.string.main_inspect_partitions_none))
                    } else {
                        inspection.partitions.forEach { partition ->
                            val boot = getString(
                                if (partition.bootable) R.string.main_inspect_bootable
                                else R.string.main_inspect_not_bootable,
                            )
                            val endSector = partition.startSector + partition.sectorCount - 1L
                            val sizeBytes = partition.sectorCount * inspection.blockSize.toLong()
                            appendLine(
                                getString(
                                    R.string.main_inspect_partition_line,
                                    partition.index,
                                    partition.typeHex,
                                    boot,
                                    partition.startSector,
                                    endSector,
                                    ByteFormatter.format(sizeBytes),
                                ),
                            )
                        }
                    }
                    appendLine(getString(R.string.main_inspect_boot_sector_lba, inspection.bootSector.lba))
                    appendLine(
                        getString(
                            if (inspection.bootSector.hasSignature) R.string.main_inspection_boot_signature_present
                            else R.string.main_inspection_boot_signature_missing,
                        ),
                    )
                    appendLine(
                        getString(
                            R.string.main_inspect_oem,
                            inspection.bootSector.oemName.ifBlank { getString(R.string.main_value_unknown) },
                        ),
                    )
                    appendLine(
                        getString(
                            R.string.main_line_volume_label,
                            inspection.bootSector.volumeLabel ?: getString(R.string.main_value_unknown),
                        ),
                    )
                    appendLine(
                        getString(
                            R.string.main_inspection_file_system,
                            inspection.bootSector.fileSystem ?: getString(R.string.main_value_unknown),
                        ),
                    )
                    appendLine(
                        getString(
                            if (inspection.looksLikeFreeDos) R.string.main_inspect_freedos_likely
                            else R.string.main_inspect_freedos_not_detected,
                        ),
                    )
                    val detectedFileSystem = inspection.bootSector.fileSystem.orEmpty()
                    when {
                        inspection.partitions.any { it.typeHex == "0x0C" } &&
                            detectedFileSystem.contains("FAT32", ignoreCase = true) ->
                            appendLine(getString(R.string.main_inspect_recovery_fat32))
                        inspection.partitions.any { it.typeHex == "0x07" } &&
                            detectedFileSystem.contains("exFAT", ignoreCase = true) ->
                            appendLine(getString(R.string.main_inspect_recovery_exfat))
                    }
                    inspection.freeDosEvidence.forEach { evidence ->
                        appendLine(getString(R.string.main_inspect_evidence, evidence))
                    }
                }
                main.post { showMessage(getString(R.string.main_title_boot_media_inspection), message) }
            }
        }
    }

    private fun showOfficialImages() {
        val labels = OfficialImageCatalog.current.map { image ->
            "${image.name}\n${getString(image.releaseRes)}"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.main_select_current_iso_title))
            .setItems(labels) { _, which ->
                safeAction(getString(R.string.main_select_current_iso_title)) {
                    selectOfficialImage(OfficialImageCatalog.current[which])
                }
            }
            .show()
            .trackedDialog()
    }

    private fun selectOfficialImage(image: OfficialImage) {
        val release = getString(image.releaseRes)
        val note = getString(image.noteRes)
        val directUrl = image.directImageUrl
        if (directUrl == null) {
            AlertDialog.Builder(this)
                .setTitle(image.name)
                .setMessage(
                    getString(
                        R.string.main_official_image_page_details,
                        release,
                        note,
                        image.pageUrl,
                    ),
                )
                .setNegativeButton(getString(R.string.main_dialog_cancel), null)
                .setPositiveButton(getString(R.string.main_dialog_open_official_page)) { _, _ ->
                    openUrl(image.pageUrl)
                }
                .show()
                .trackedDialog()
            return
        }

        bootMode = BootMode.Url
        urlInput.setText(directUrl)
        checksumInput.setText("")
        val checksumBeforeFetch = checksumInput.text?.toString().orEmpty()
        renderBootSelection()
        val checksumUrl = image.checksumUrl
        if (checksumUrl != null) {
            setStatus(getString(R.string.main_status_url_selected_fetching_sha256, image.name))
            Thread {
                val resolved = runCatching {
                    ChecksumManifestParser.fetchSha256ForImage(checksumUrl, directUrl)
                }.getOrNull()
                main.post {
                    if (isFinishing || isDestroyed) return@post
                    if (bootMode != BootMode.Url) return@post
                    if (currentOperation != null || pendingBackup != null) return@post
                    val sameUrl = urlInput.text?.toString() == directUrl
                    val checksumUntouched =
                        checksumInput.text?.toString().orEmpty() == checksumBeforeFetch
                    if (!sameUrl || !checksumUntouched) return@post
                    if (resolved != null) {
                        checksumInput.setText(resolved)
                        setStatus(getString(R.string.main_status_url_and_sha256_loaded, image.name))
                    } else {
                        setStatus(getString(R.string.main_status_iso_url_selected, image.name))
                    }
                }
            }.start()
        } else {
            setStatus(getString(R.string.main_status_iso_url_selected, image.name))
        }
        val message = if (checksumUrl != null) {
            getString(
                R.string.main_official_image_copied_with_checksum,
                release,
                checksumUrl,
                note,
            )
        } else {
            getString(R.string.main_official_image_copied, release, note)
        }
        showMessage(image.name, message)
    }

    private fun openUrl(url: String) {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }

    private fun showPayloadStatus() {
        showMessage(getString(R.string.main_title_payload_status), PayloadCatalog.summary(this))
    }

    private fun confirmAndWriteUefiNtfsHelper() {
        val device = selectedDevice
        if (device == null) {
            setStatus(getString(R.string.main_status_select_usb_device_first))
            return
        }
        if (!usbManager.hasPermission(device.device)) {
            requestSelectedUsbPermission()
            return
        }
        if (!PayloadCatalog.isPackaged(this, "uefi-ntfs")) {
            setStatus(getString(R.string.main_error_uefi_ntfs_not_packaged))
            return
        }

        AlertDialog.Builder(this)
            .setTitle(getString(R.string.main_uefi_ntfs_confirm_title))
            .setMessage(getString(R.string.main_uefi_ntfs_confirm_message, device.label))
            .setNegativeButton(getString(R.string.main_dialog_cancel), null)
            .setPositiveButton(getString(R.string.main_dialog_write_layout)) { _, _ ->
                safeAction(getString(R.string.main_action_write_uefi_ntfs_layout)) {
                    writeUefiNtfsHelper(device)
                }
            }
            .show()
            .trackedDialog()
    }

    private fun writeUefiNtfsHelper(device: UsbMassStorageDevice) {
        runIo(getString(R.string.main_title_writing_uefi_ntfs_layout)) { _ ->
            UsbDeviceOpener.open(device).useBlockDevice { blockDevice ->
                val helperImage = assets.open(UEFI_NTFS_IMAGE_ASSET).use { it.readBytes() }
                // Explicit MBR partition-table mode (0x07 + 0xEF). Not GPT hybrid.
                val layout = UefiNtfsRuntimeWriter(
                    blockDevice = blockDevice,
                    mode = UefiNtfsPartitionTableMode.Mbr,
                    payloadSource = { helperImage },
                ).write()
                val pinnedSignedPayload = UefiNtfsSecureBootVerifier()
                    .matchesPinnedSignedPayload(helperImage, UefiArchitecture.X64)
                val pinnedSignedPayloadLabel = getString(
                    if (pinnedSignedPayload) R.string.ctr_value_yes else R.string.ctr_value_no,
                )
                postStatus(
                    getString(
                        R.string.main_status_uefi_ntfs_written,
                        device.label,
                        layout.mode.uiName(),
                        layout.dataStartSector,
                        layout.helperStartSector,
                        pinnedSignedPayloadLabel,
                    ),
                )
                main.post {
                    showMessage(
                        getString(R.string.main_title_uefi_ntfs_layout),
                        buildString {
                            appendLine(
                                getString(
                                    R.string.main_uefi_ntfs_line_mode,
                                    layout.mode.uiName(),
                                ),
                            )
                            appendLine(getString(R.string.main_uefi_ntfs_line_written))
                            appendLine(
                                getString(
                                    R.string.main_uefi_ntfs_line_data,
                                    layout.dataStartSector,
                                    layout.dataSectorCount,
                                ),
                            )
                            appendLine(
                                getString(
                                    R.string.main_uefi_ntfs_line_helper,
                                    layout.helperStartSector,
                                    layout.helperSectorCount,
                                ),
                            )
                            appendLine(
                                getString(
                                    R.string.main_uefi_ntfs_line_size,
                                    ByteFormatter.format(helperImage.size.toLong()),
                                ),
                            )
                            appendLine(
                                getString(
                                    R.string.main_uefi_ntfs_line_pinned,
                                    pinnedSignedPayloadLabel,
                                ),
                            )
                            appendLine(getString(R.string.main_uefi_ntfs_line_secure_boot))
                            appendLine(getString(R.string.main_uefi_ntfs_line_ntfs_not_written))
                        },
                    )
                }
            }
        }
    }

    private fun confirmAndWriteFreeDos() {
        val device = selectedDevice
        if (device == null) {
            setStatus(getString(R.string.main_status_select_usb_device_first))
            return
        }
        if (!usbManager.hasPermission(device.device)) {
            requestSelectedUsbPermission()
            return
        }
        if (!PayloadCatalog.isPackaged(this, "freedos-image")) {
            setStatus(getString(R.string.main_freedos_not_packaged))
            return
        }

        val imageSize = readPackagedAssetSize(FREEDOS_IMAGE_SIZE_ASSET)
            ?: error(getString(R.string.main_error_missing_freedos_size_sidecar))

        AlertDialog.Builder(this)
            .setTitle(getString(R.string.main_freedos_confirm_title))
            .setMessage(
                getString(
                    R.string.main_freedos_confirm_message,
                    device.label,
                    ByteFormatter.format(imageSize),
                ),
            )
            .setNegativeButton(getString(R.string.main_dialog_cancel), null)
            .setPositiveButton(getString(R.string.main_dialog_write_freedos)) { _, _ ->
                safeAction(getString(R.string.main_action_write_freedos_usb)) {
                    writeFreeDosImage(device, imageSize)
                }
            }
            .show()
            .trackedDialog()
    }

    private fun writeFreeDosImage(device: UsbMassStorageDevice, imageSize: Long) {
        runIo(getString(R.string.main_title_writing_freedos_usb)) { token ->
            UsbDeviceOpener.open(device).useBlockDevice { blockDevice ->
                WritePlan("FreeDOS", imageSize, device.label, blockDevice.sizeBytes).validate()
                assets.open(FREEDOS_IMAGE_ASSET).use { input ->
                    RawImageWriter(blockDevice).write(
                        image = input,
                        imageSize = imageSize,
                        cancellationToken = token,
                    ) { progress ->
                        postProgress(
                            getString(
                                R.string.main_progress_writing_freedos,
                                progress.percent,
                                ByteFormatter.format(progress.bytesDone),
                            ),
                            progress.percent,
                        )
                    }
                }
                postStatus(getString(R.string.main_status_freedos_written, device.label))
            }
        }
    }

    private fun readPackagedAssetSize(path: String): Long? =
        runCatching {
            assets.open(path).bufferedReader().use { reader ->
                reader.readText().trim().toLong()
            }
        }.getOrNull()

    private fun pickZipExtractTree() {
        val image = selectedImage
        if (image == null) {
            setStatus(getString(R.string.main_status_select_archive_first))
            return
        }
        val kind = ArchivePlan.classify(image.name)
        if (kind != ArchiveKind.Zip && kind != ArchiveKind.SevenZip) {
            setStatus(getString(R.string.main_status_archive_kind_unsupported, kind.uiName()))
            return
        }
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
            )
        }
        pendingActivityRequest = REQ_PICK_EXTRACT_TREE
        startActivityForResult(intent, REQ_PICK_EXTRACT_TREE)
    }

    private fun extractZipToTree(treeUri: Uri) {
        val image = selectedImage
        if (image == null) {
            setStatus(getString(R.string.main_status_select_archive_first))
            return
        }
        runIo(getString(R.string.main_title_extracting_archive)) { token ->
            val sink = SafTreeArchiveSink(contentResolver, treeUri)
            val onEntry = { entry: io.github.rufid.archive.ArchiveEntryInfo ->
                postStatus(getString(R.string.main_status_extracting_entry, entry.path))
            }
            val onProgress = { progress: Progress ->
                postProgress(
                    getString(
                        R.string.main_progress_extracted,
                        ByteFormatter.format(progress.bytesDone),
                        image.name,
                    ),
                    progress.percent,
                )
            }
            if (ArchivePlan.classify(image.name) == ArchiveKind.SevenZip) {
                val staged = File.createTempFile("rufid-archive-", ".7z", cacheDir)
                try {
                    image.open(contentResolver).use { input ->
                        staged.outputStream().use { output ->
                            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                            while (true) {
                                token.throwIfCancelled()
                                val count = input.read(buffer)
                                if (count < 0) break
                                output.write(buffer, 0, count)
                            }
                        }
                    }
                    SevenZipArchiveExtractor().extract(staged, sink, token, onEntry, onProgress)
                } finally {
                    staged.delete()
                }
            } else {
                image.open(contentResolver).use { input ->
                    ZipArchiveExtractor().extract(input, sink, token, onEntry, onProgress)
                }
            }
            postStatus(getString(R.string.main_status_archive_extraction_finished, image.name))
        }
    }

    private fun cancelCurrentOperation() {
        val token = currentOperation
        if (token == null) {
            setStatus(getString(R.string.main_status_no_operation_running))
        } else {
            token.cancel()
            setStatus(getString(R.string.main_status_cancelling_operation))
        }
    }

    private fun runIo(title: String, work: (CancellationToken) -> Unit) {
        val startedStatus = getString(R.string.main_status_started, title)
        runIoOperation(
            title = title,
            work = { token ->
                work(token)
                Unit
            },
        ) { outcome ->
            when (outcome) {
                is IoResult.Success -> {
                    progressBar.progress = 100
                    if (statusText.text.toString() == startedStatus) {
                        statusText.text = getString(R.string.main_status_finished, title)
                    }
                }
                IoResult.Cancelled -> setStatus(getString(R.string.main_status_cancelled, title))
                is IoResult.Failure -> setStatus(
                    getString(R.string.main_status_failed, title, LastErrorReport.userMessage(outcome.error)),
                )
            }
        }
    }

    @SuppressLint("Wakelock", "WakelockTimeout")
    private fun <T> runIoOperation(
        title: String,
        work: (CancellationToken) -> T,
        onCompleted: (IoResult<T>) -> Unit,
    ) {
        if (currentOperation != null) {
            setStatus(getString(R.string.main_status_another_operation_running))
            return
        }

        val token = CancellationToken.active()
        val wakeLock = operationWakeLock(title)
        currentOperation = token
        setProgressBarValue(0)
        setStatus(getString(R.string.main_status_started, title))
        Thread {
            var outcome: IoResult<T> = IoResult.Failure(
                IllegalStateException("Operation ended without a result."),
            )
            try {
                wakeLock.acquire()
                val value = work(token)
                outcome = if (token.isCancelled) IoResult.Cancelled else IoResult.Success(value)
            } catch (_: OperationCancelledException) {
                outcome = IoResult.Cancelled
            } catch (error: Throwable) {
                LastErrorReport.write(this, title, error)
                outcome = IoResult.Failure(error)
            } finally {
                if (wakeLock.isHeld) wakeLock.release()
            }
            main.post {
                if (currentOperation === token) currentOperation = null
                if (isFinishing || isDestroyed) return@post
                onCompleted(outcome)
                scheduleLocaleRefreshIfIdle()
            }
        }.start()
    }

    private fun operationWakeLock(title: String): PowerManager.WakeLock {
        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        return powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$WAKE_LOCK_TAG:$title").apply {
            setReferenceCounted(false)
        }
    }

    private fun safeAction(title: String, action: () -> Unit) {
        try {
            action()
        } catch (_: OperationCancelledException) {
            setStatus(getString(R.string.main_status_cancelled, title))
        } catch (error: Throwable) {
            LastErrorReport.write(this, title, error)
            setStatus(getString(R.string.main_status_failed, title, LastErrorReport.userMessage(error)))
        }
    }

    private fun postProgress(message: String, percent: Int) {
        main.post {
            if (isDestroyed) return@post
            progressBar.progress = percent.coerceIn(0, 100)
            statusText.text = message
        }
    }

    private fun postStatus(message: String) {
        main.post { if (!isDestroyed) setStatus(message) }
    }

    private fun showMessage(title: String, message: String) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(getString(R.string.main_dialog_ok), null)
            .show()
            .trackedDialog()
    }

    private fun showLastErrorReport() {
        val report = LastErrorReport.read(this) ?: getString(R.string.main_no_error_report)
        showMessage(getString(R.string.main_title_last_error_report), report)
    }

    private fun setStatus(message: String) {
        statusText.text = message
    }

    private fun setProgressBarValue(percent: Int) {
        progressBar.progress = percent.coerceIn(0, 100)
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private fun registerUsbReceiver() {
        val filter = IntentFilter(ACTION_USB_PERMISSION).apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(usbPermissionReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(usbPermissionReceiver, filter)
        }
    }

    private fun android.content.ContentResolver.takePersistableUriPermissionSafe(uri: Uri, flags: Int) {
        try {
            takePersistableUriPermission(uri, flags)
        } catch (_: SecurityException) {
            // Some providers grant one-shot access only.
        }
    }

    private inline fun <T> io.github.rufid.usb.UsbScsiBlockDevice.useBlockDevice(block: (io.github.rufid.usb.UsbScsiBlockDevice) -> T): T {
        try {
            return block(this)
        } finally {
            close()
        }
    }

    private fun UsbMassStorageDevice.vidPidLabel(): String =
        "0x%04X:0x%04X".format(device.vendorId, device.productId)

    private fun IsoWriteMode.uiName(): String = getString(
        when (this) {
            IsoWriteMode.RawImage -> R.string.main_write_mode_raw
            IsoWriteMode.WindowsFat32 -> R.string.main_write_mode_windows_fat32
            IsoWriteMode.WinPeFat32 -> R.string.main_write_mode_winpe_fat32
            IsoWriteMode.WindowsNtfsMbr -> R.string.main_write_mode_windows_ntfs_mbr
            IsoWriteMode.WindowsNtfsGpt -> R.string.main_write_mode_windows_ntfs_gpt
        },
    )

    private fun Progress.Phase.uiName(): String = getString(
        when (this) {
            Progress.Phase.Writing -> R.string.main_phase_writing
            Progress.Phase.Verifying -> R.string.main_phase_verifying
            Progress.Phase.Populating -> R.string.main_phase_populating
            Progress.Phase.VerifyingNtfs -> R.string.main_phase_verifying_ntfs
            Progress.Phase.CopyingSparse -> R.string.main_phase_copying_sparse
            Progress.Phase.ComparingSparse -> R.string.main_phase_comparing_sparse
            Progress.Phase.Finished -> R.string.main_phase_finished
        },
    )

    private fun FileSystemType.uiName(): String = getString(
        when (this) {
            FileSystemType.Fat16 -> R.string.main_fs_fat16
            FileSystemType.Fat32 -> R.string.main_fs_fat32
            FileSystemType.ExFat -> R.string.main_fs_exfat
            FileSystemType.Ntfs -> R.string.main_fs_ntfs
            FileSystemType.Ext2 -> R.string.main_fs_ext2
            FileSystemType.Ext3 -> R.string.main_fs_ext3
            FileSystemType.Ext4 -> R.string.main_fs_ext4
        },
    )

    private fun ImageKind.uiName(): String = getString(
        when (this) {
            ImageKind.RawImage -> R.string.main_image_kind_raw
            ImageKind.Iso -> R.string.main_image_kind_iso
            ImageKind.Dmg -> R.string.main_image_kind_dmg
            ImageKind.WindowsIsoCandidate -> R.string.main_image_kind_windows_candidate
            ImageKind.RaspberryPiImage -> R.string.main_image_kind_raspberry_pi
            ImageKind.Archive -> R.string.main_image_kind_archive
            ImageKind.Unknown -> R.string.main_image_kind_unknown
        },
    )

    private fun ArchiveKind.uiName(): String = getString(
        when (this) {
            ArchiveKind.Zip -> R.string.main_archive_kind_zip
            ArchiveKind.SevenZip -> R.string.main_archive_kind_7z
            ArchiveKind.Tar -> R.string.main_archive_kind_tar
            ArchiveKind.GZip -> R.string.main_archive_kind_gzip
            ArchiveKind.Xz -> R.string.main_archive_kind_xz
            ArchiveKind.Wim -> R.string.main_archive_kind_wim
            ArchiveKind.Unknown -> R.string.main_archive_kind_unknown
        },
    )

    private fun PartitionTableType.uiName(): String = getString(
        when (this) {
            PartitionTableType.Mbr -> R.string.main_partition_table_mbr
            PartitionTableType.Gpt -> R.string.main_partition_table_gpt
        },
    )

    private fun UefiNtfsPartitionTableMode.uiName(): String = getString(
        when (this) {
            UefiNtfsPartitionTableMode.Mbr -> R.string.main_uefi_ntfs_mode_mbr
            UefiNtfsPartitionTableMode.Gpt -> R.string.main_uefi_ntfs_mode_gpt
        },
    )

    companion object {
        private const val ACTION_USB_PERMISSION = "io.github.rufid.USB_PERMISSION"
        private const val REQ_PICK_IMAGE = 10
        private const val REQ_CREATE_BACKUP = 11
        private const val REQ_PICK_EXTRACT_TREE = 12
        private const val REQ_PICK_RECOVERY_EXPORT_TREE = 13
        private const val FREEDOS_IMAGE_ASSET = "payloads/dos/freedos.img"
        private const val FREEDOS_IMAGE_SIZE_ASSET = "payloads/dos/freedos.img.size"
        private const val UEFI_NTFS_IMAGE_ASSET = "payloads/uefi/uefi-ntfs.img"
        private const val WAKE_LOCK_TAG = "Rufid:IoOperation"
    }
}

private fun Long.toHex8(): String =
    toString(16).uppercase().padStart(8, '0')

private fun recoveryVerificationText(context: Context, fileSystemType: FileSystemType): String =
    when (fileSystemType) {
        FileSystemType.Fat32 -> context.getString(R.string.main_recovery_verify_fat32)
        FileSystemType.ExFat -> context.getString(R.string.main_recovery_verify_exfat)
        else -> context.getString(R.string.main_recovery_verify_other)
    }

private fun recoveryVerifiedMetadata(context: Context, fileSystemType: FileSystemType): String =
    when (fileSystemType) {
        FileSystemType.Fat32 -> context.getString(R.string.main_recovery_verified_fat32)
        FileSystemType.ExFat -> context.getString(R.string.main_recovery_verified_exfat)
        else -> context.getString(R.string.main_recovery_verified_other)
    }
