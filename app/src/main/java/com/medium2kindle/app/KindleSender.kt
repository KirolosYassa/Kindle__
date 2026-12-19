package com.medium2kindle.app

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Properties
import javax.activation.DataHandler
import javax.activation.FileDataSource
import javax.mail.Authenticator
import javax.mail.Message
import javax.mail.PasswordAuthentication
import javax.mail.Session
import javax.mail.Transport
import javax.mail.internet.InternetAddress
import javax.mail.internet.MimeBodyPart
import javax.mail.internet.MimeMessage
import javax.mail.internet.MimeMultipart
import javax.mail.internet.MimeUtility

data class SmtpConfig(
    val kindleEmail: String,
    val senderEmail: String,
    val appPassword: String,
    val smtpHost: String = "smtp.gmail.com",
    val smtpPort: String = "587"
) {
    fun isConfigured(): Boolean =
        kindleEmail.isNotBlank() && senderEmail.isNotBlank() && appPassword.isNotBlank()
}

object KindleSender {

    fun shareToKindleApp(context: Context, epubFile: File, article: ExtractedArticle) {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            epubFile
        )
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/epub+zip"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, article.title)
            putExtra(Intent.EXTRA_TITLE, article.title)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            setPackage("com.amazon.kindle")
        }

        val pm = context.packageManager
        if (intent.resolveActivity(pm) != null) {
            context.startActivity(intent)
        } else {
            // Fallback to system chooser if Kindle app package isn't matched
            intent.setPackage(null)
            context.startActivity(Intent.createChooser(intent, "Send EPUB to Kindle"))
        }
    }

    fun shareEpubChooser(context: Context, epubFile: File, title: String) {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            epubFile
        )
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/epub+zip"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, title)
            putExtra(Intent.EXTRA_TITLE, title)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Open or Share EPUB"))
    }

    suspend fun sendViaSmtp(
        epubFile: File,
        article: ExtractedArticle,
        config: SmtpConfig
    ) = sendFileViaSmtp(
        file = epubFile,
        subjectText = "${article.title} - ${article.author}",
        bodyText = "Converted to EPUB: ${article.title} by ${article.author} (${article.formattedReadingStats()})",
        config = config
    )

    suspend fun sendFileViaSmtp(
        file: File,
        subjectText: String,
        bodyText: String,
        config: SmtpConfig
    ) = withContext(Dispatchers.IO) {
        val props = Properties().apply {
            put("mail.smtp.auth", "true")
            put("mail.smtp.starttls.enable", "true")
            put("mail.smtp.host", config.smtpHost)
            put("mail.smtp.port", config.smtpPort)
            put("mail.smtp.connectiontimeout", "15000")
            put("mail.smtp.timeout", "30000")
            put("mail.smtp.writetimeout", "30000")
        }

        val session = Session.getInstance(props, object : Authenticator() {
            override fun getPasswordAuthentication(): PasswordAuthentication =
                PasswordAuthentication(config.senderEmail, config.appPassword)
        })

        val encodedFileName = try {
            MimeUtility.encodeText(file.name, "UTF-8", null)
        } catch (_: Exception) {
            file.name
        }

        val message = MimeMessage(session).apply {
            setFrom(InternetAddress(config.senderEmail))
            setRecipients(Message.RecipientType.TO, InternetAddress.parse(config.kindleEmail))
            setSubject(subjectText, "UTF-8")

            val textPart = MimeBodyPart().apply {
                setText(bodyText, "UTF-8")
            }
            val filePart = MimeBodyPart().apply {
                dataHandler = DataHandler(FileDataSource(file))
                fileName = encodedFileName
            }
            setContent(MimeMultipart().apply {
                addBodyPart(textPart)
                addBodyPart(filePart)
            })
        }

        Transport.send(message)
    }
}
