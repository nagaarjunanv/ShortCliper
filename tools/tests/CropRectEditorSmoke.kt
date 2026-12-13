import com.digiclips.pro.editor.CropRectEditor
import com.digiclips.pro.editor.CropResizeHandle
import com.digiclips.pro.editor.NormalizedCropRect
import kotlin.random.Random

fun main() {
    val base = NormalizedCropRect(0.2f, 0.2f, 0.8f, 0.8f)
    for (handle in CropResizeHandle.values()) {
        val moved = CropRectEditor.resize(base, handle, 0.07f, -0.06f)
        check(moved.left >= 0f && moved.top >= 0f && moved.right <= 1f && moved.bottom <= 1f)
        check(moved.right - moved.left >= CropRectEditor.MIN_WIDTH - 1e-6f)
        check(moved.bottom - moved.top >= CropRectEditor.MIN_HEIGHT - 1e-6f)
    }
    val edge = CropRectEditor.resize(NormalizedCropRect(0f, 0f, 0.03f, 0.02f), CropResizeHandle.TOP_LEFT, -1f, -1f)
    check(edge.left == 0f && edge.top == 0f)
    check(edge.right - edge.left >= CropRectEditor.MIN_WIDTH)
    check(edge.bottom - edge.top >= CropRectEditor.MIN_HEIGHT)
    val invalid = CropRectEditor.normalize(NormalizedCropRect(Float.NaN, -5f, Float.POSITIVE_INFINITY, Float.NaN))
    check(invalid.left.isFinite() && invalid.top.isFinite() && invalid.right.isFinite() && invalid.bottom.isFinite())
    val moved = CropRectEditor.move(base, Float.NaN, Float.POSITIVE_INFINITY)
    check(moved == base)
    val random = Random(2152)
    repeat(5_000) {
        val left = random.nextFloat() * 0.92f
        val top = random.nextFloat() * 0.92f
        val right = (left + random.nextFloat() * (1f - left)).coerceAtMost(1f)
        val bottom = (top + random.nextFloat() * (1f - top)).coerceAtMost(1f)
        val rect = CropRectEditor.normalize(NormalizedCropRect(left, top, right, bottom))
        val handle = CropResizeHandle.values()[random.nextInt(CropResizeHandle.values().size)]
        val result = CropRectEditor.resize(rect, handle, random.nextFloat() * 4f - 2f, random.nextFloat() * 4f - 2f)
        check(result.left >= 0f && result.top >= 0f && result.right <= 1f && result.bottom <= 1f)
        check(result.right - result.left >= CropRectEditor.MIN_WIDTH - 1e-6f)
        check(result.bottom - result.top >= CropRectEditor.MIN_HEIGHT - 1e-6f)
    }
    println("PASS: 8 handles, edge bounds, min dimensions, corrupt state, non-finite deltas, 5,000 randomized resize cases")
}
