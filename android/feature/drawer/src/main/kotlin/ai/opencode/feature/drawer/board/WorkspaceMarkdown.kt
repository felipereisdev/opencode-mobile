package ai.opencode.feature.drawer.board

import ai.opencode.core.dependencies.PasteboardClient
import ai.opencode.core.dependencies.dependency
import ai.opencode.core.haptics.Haptic
import ai.opencode.core.haptics.HapticsClient
import ai.opencode.core.ui.OpenCodeIcon
import ai.opencode.core.ui.OpenCodeShape
import ai.opencode.core.ui.OpenCodeTextStyles
import ai.opencode.core.ui.OpenCodeTheme
import ai.opencode.core.ui.SFSymbol
import ai.opencode.feature.drawer.R
import ai.opencode.feature.media.LinkMenuAction
import ai.opencode.feature.media.LinkShareSheet
import ai.opencode.feature.media.OpenURLClient
import ai.opencode.feature.transcript.LocalTranscriptRowContext
import ai.opencode.feature.transcript.TranscriptAction
import ai.opencode.feature.transcript.TranscriptDisclosureState
import ai.opencode.feature.transcript.TranscriptRowContext
import ai.opencode.feature.transcript.markdown.OpenCodeMarkdownBlock
import ai.opencode.feature.transcript.markdown.ui.InlineLinkStyle
import ai.opencode.feature.transcript.markdown.ui.LocalInlineLinkStyle
import ai.opencode.feature.transcript.markdown.ui.MarkdownBlockView
import ai.opencode.feature.transcript.markdown.ui.currentMarkdownStyle
import ai.opencode.server.BoardClient
import ai.opencode.server.OpenCodeServer
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Longer Markdown is parsed off the main thread. */
private const val PARSED_IN_PLACE = 4_000

/**
 * Markdown a person or an agent wrote for the board or the wiki, drawn with the transcript's
 * blocks. `attachments/<blob>/<name>` is a task's file on the server.
 */
@Composable
internal fun WorkspaceMarkdown(source: String, server: OpenCodeServer, modifier: Modifier = Modifier) {
    val blocks by produceState(
        initialValue = remember { if (source.length <= PARSED_IN_PLACE) OpenCodeMarkdownBlock.blocks(source, inlineCache = null) else emptyList() },
        source,
    ) {
        value = withContext(Dispatchers.Default) { OpenCodeMarkdownBlock.blocks(source, inlineCache = null) }
    }
    val scope = rememberCoroutineScope()
    val context = remember(server) {
        TranscriptRowContext(
            server = server,
            sessionID = null,
            directory = null,
            disclosure = TranscriptDisclosureState(),
            send = { perform(it, scope) },
            imagePreviews = false,
        )
    }
    val style = currentMarkdownStyle()
    CompositionLocalProvider(
        LocalTranscriptRowContext provides context,
        LocalInlineLinkStyle provides InlineLinkStyle.Today,
    ) {
        Column(modifier.fillMaxWidth()) {
            blocks.forEachIndexed { index, block ->
                key(block.id) {
                    val gap = style.gap(if (index == 0) null else blocks[index - 1].kind, block.kind)
                    val image = block.kind as? OpenCodeMarkdownBlock.Kind.Image
                    val blobID = image?.let { blobReference(it.source) }
                    if (image != null && blobID != null) {
                        BlobImage(blobID, image.alt, server, Modifier.padding(top = gap))
                    } else {
                        MarkdownBlockView(block, gap = gap)
                    }
                }
            }
        }
    }
}

/** The blob of `attachments/<blob>/<name>`, a task's file as its Markdown names it. */
internal fun blobReference(source: String): String? {
    val parts = source.split('/')
    return if (parts.size >= 2 && parts[0] == "attachments") parts[1].ifEmpty { null } else null
}

/** Only the web and mail leave the page: files are under Files. */
internal fun opensOutside(url: String): Boolean = listOf("https://", "http://", "mailto:").any { url.startsWith(it, ignoreCase = true) }

private fun perform(action: TranscriptAction, scope: CoroutineScope) {
    when (action) {
        is TranscriptAction.LinkTapped -> if (opensOutside(action.url)) scope.launch { dependency(OpenURLClient).open(action.url) }
        is TranscriptAction.LinkMenu -> when (action.action) {
            LinkMenuAction.OpenInSafari, LinkMenuAction.OpenInApp, LinkMenuAction.OpenInAppBrowser ->
                if (opensOutside(action.url)) scope.launch { dependency(OpenURLClient).openInBrowser(action.url) }
            LinkMenuAction.Copy -> scope.launch { dependency(PasteboardClient).setURL(action.url) }
            LinkMenuAction.Share -> dependency(LinkShareSheet).present(action.url)
            LinkMenuAction.OpenSession, LinkMenuAction.CopySessionID -> Unit
        }
        is TranscriptAction.CopyTextTapped -> if (action.text.isNotEmpty()) {
            dependency(HapticsClient).play(Haptic.tap)
            scope.launch { dependency(PasteboardClient).setString(action.text) }
        }
        else -> Unit
    }
}

private sealed interface BlobState {
    data object Loading : BlobState
    data object Failed : BlobState
    data class Loaded(val bitmap: Bitmap) : BlobState
}

/** An image kept with a task. */
@Composable
private fun BlobImage(blobID: String, alt: String, server: OpenCodeServer, modifier: Modifier) {
    val state by produceState<BlobState>(BlobState.Loading, blobID, server) {
        value = try {
            val data = dependency(BoardClient).blob(server, blobID)
            withContext(Dispatchers.Default) { decode(data) }?.let(BlobState::Loaded) ?: BlobState.Failed
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            BlobState.Failed
        }
    }
    val colors = OpenCodeTheme.colors
    Box(modifier) {
        when (val shown = state) {
            BlobState.Loading -> Box(
                Modifier.fillMaxWidth().height(160.dp).background(colors.inlineCodeFill, OpenCodeShape.control),
                contentAlignment = Alignment.Center,
            ) { WorkspaceSpinner() }
            BlobState.Failed -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OpenCodeIcon(SFSymbol.Photo, contentDescription = null, size = 18.dp, tint = colors.secondaryText)
                Text(alt.ifEmpty { stringResource(R.string.drawer_board_image_failed) }, style = OpenCodeTextStyles.footnote, color = colors.secondaryText)
            }
            is BlobState.Loaded -> Image(
                shown.bitmap.asImageBitmap(),
                contentDescription = alt.ifEmpty { stringResource(R.string.drawer_board_image) },
                contentScale = ContentScale.FillWidth,
                modifier = Modifier
                    .widthIn(max = min(with(LocalDensity.current) { shown.bitmap.width.toDp() }, WorkspaceContentWidth))
                    .fillMaxWidth()
                    .clip(OpenCodeShape.control),
            )
        }
    }
}

/** At most about 2,000 pixels a side: enough for the page's width. */
private fun decode(data: ByteArray): Bitmap? {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(data, 0, data.size, options)
    if (options.outWidth <= 0 || options.outHeight <= 0) return null
    var sample = 1
    while (maxOf(options.outWidth, options.outHeight) / sample > 2_048) sample *= 2
    return BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply { inSampleSize = sample })
}
