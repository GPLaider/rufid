package io.github.rufid.windows

import io.github.rufid.core.ExtractableIsoFile
import io.github.rufid.core.normalizeIsoPath

data class WindowsCustomizationOptions(
    val bypassHardwareRequirements: Boolean = false,
    val bypassOnlineAccount: Boolean = false,
    val disableBitLocker: Boolean = false,
    val skipPrivacyQuestions: Boolean = false,
) {
    val isEnabled: Boolean
        get() = bypassHardwareRequirements ||
            bypassOnlineAccount ||
            disableBitLocker ||
            skipPrivacyQuestions

    fun summary(): String {
        if (!isEnabled) return "None"
        val items = mutableListOf<String>()
        if (bypassHardwareRequirements) items += "Bypass TPM/SecureBoot/RAM/CPU"
        if (bypassOnlineAccount) items += "Bypass online MS account (BypassNRO)"
        if (disableBitLocker) items += "Disable auto BitLocker"
        if (skipPrivacyQuestions) items += "Skip privacy prompts"
        return items.joinToString(", ")
    }
}

/**
 * Generates a standard Windows Setup `autounattend.xml` answer file for opt-in
 * installation customizations. Compatible with both FAT32 and NTFS UEFI:NTFS
 * Windows installation layouts.
 */
object WindowsUnattendGenerator {
    const val ANSWER_FILE_PATH = "autounattend.xml"

    fun generateXml(options: WindowsCustomizationOptions): String {
        require(options.isEnabled) { "At least one Windows customization option must be enabled." }

        val sb = StringBuilder()
        sb.appendLine("""<?xml version="1.0" encoding="utf-8"?>""")
        sb.appendLine("""<unattend xmlns="urn:schemas-microsoft-com:unattend">""")

        if (options.bypassHardwareRequirements) {
            sb.appendLine("""  <settings pass="windowsPE">""")
            sb.appendLine("""    <component name="Microsoft-Windows-Setup" processorArchitecture="amd64" publicKeyToken="31bf3856ad364e35" language="neutral" versionScope="nonSxS" xmlns:wcm="http://schemas.microsoft.com/WMIConfig/2002/State">""")
            sb.appendLine("""      <RunSynchronous>""")
            val labKeys = listOf(
                "BypassTPMCheck",
                "BypassSecureBootCheck",
                "BypassRAMCheck",
                "BypassCPUCheck",
                "BypassStorageCheck",
            )
            labKeys.forEachIndexed { idx, key ->
                val order = idx + 1
                sb.appendLine("""        <RunSynchronousCommand wcm:action="add">""")
                sb.appendLine("""          <Order>$order</Order>""")
                sb.appendLine("""          <Path>reg add HKLM\SYSTEM\Setup\LabConfig /v $key /t REG_DWORD /d 1 /f</Path>""")
                sb.appendLine("""        </RunSynchronousCommand>""")
            }
            sb.appendLine("""      </RunSynchronous>""")
            sb.appendLine("""    </component>""")
            sb.appendLine("""  </settings>""")
        }

        if (options.bypassOnlineAccount || options.disableBitLocker) {
            sb.appendLine("""  <settings pass="specialize">""")
            sb.appendLine("""    <component name="Microsoft-Windows-Deployment" processorArchitecture="amd64" publicKeyToken="31bf3856ad364e35" language="neutral" versionScope="nonSxS" xmlns:wcm="http://schemas.microsoft.com/WMIConfig/2002/State">""")
            sb.appendLine("""      <RunSynchronous>""")
            var order = 1
            if (options.bypassOnlineAccount) {
                sb.appendLine("""        <RunSynchronousCommand wcm:action="add">""")
                sb.appendLine("""          <Order>${order++}</Order>""")
                sb.appendLine("""          <Path>reg add HKLM\SOFTWARE\Microsoft\Windows\CurrentVersion\OOBE /v BypassNRO /t REG_DWORD /d 1 /f</Path>""")
                sb.appendLine("""        </RunSynchronousCommand>""")
            }
            if (options.disableBitLocker) {
                sb.appendLine("""        <RunSynchronousCommand wcm:action="add">""")
                sb.appendLine("""          <Order>${order++}</Order>""")
                sb.appendLine("""          <Path>reg add HKLM\SYSTEM\CurrentControlSet\Control\BitLocker /v PreventDeviceEncryption /t REG_DWORD /d 1 /f</Path>""")
                sb.appendLine("""        </RunSynchronousCommand>""")
            }
            sb.appendLine("""      </RunSynchronous>""")
            sb.appendLine("""    </component>""")
            sb.appendLine("""  </settings>""")
        }

        if (options.skipPrivacyQuestions || options.bypassOnlineAccount) {
            sb.appendLine("""  <settings pass="oobeSystem">""")
            sb.appendLine("""    <component name="Microsoft-Windows-Shell-Setup" processorArchitecture="amd64" publicKeyToken="31bf3856ad364e35" language="neutral" versionScope="nonSxS">""")
            sb.appendLine("""      <OOBE>""")
            if (options.bypassOnlineAccount) {
                sb.appendLine("""        <HideOnlineAccountScreens>true</HideOnlineAccountScreens>""")
            }
            if (options.skipPrivacyQuestions) {
                sb.appendLine("""        <HideEULAPage>true</HideEULAPage>""")
                sb.appendLine("""        <HideOEMRegistrationScreen>true</HideOEMRegistrationScreen>""")
                sb.appendLine("""        <HideWirelessSetupInOOBE>true</HideWirelessSetupInOOBE>""")
                sb.appendLine("""        <ProtectYourPC>3</ProtectYourPC>""")
            }
            sb.appendLine("""      </OOBE>""")
            sb.appendLine("""    </component>""")
            sb.appendLine("""  </settings>""")
        }

        sb.appendLine("""</unattend>""")
        return sb.toString()
    }

    fun createFile(options: WindowsCustomizationOptions): ExtractableIsoFile? {
        if (!options.isEnabled) return null
        val bytes = generateXml(options).toByteArray(Charsets.UTF_8)
        return ExtractableIsoFile(
            path = ANSWER_FILE_PATH,
            size = bytes.size.toLong(),
            reader = { fileOffset, buffer, outputOffset, length ->
                if (fileOffset >= bytes.size.toLong()) {
                    0
                } else {
                    val start = fileOffset.toInt()
                    val count = minOf(length, bytes.size - start)
                    bytes.copyInto(buffer, outputOffset, start, start + count)
                    count
                }
            },
        )
    }

    fun applyToFiles(
        files: List<ExtractableIsoFile>,
        options: WindowsCustomizationOptions,
    ): List<ExtractableIsoFile> {
        val answerFile = createFile(options) ?: return files
        val filtered = files.filterNot { it.path.normalizeIsoPath() == ANSWER_FILE_PATH }
        return filtered + answerFile
    }
}
