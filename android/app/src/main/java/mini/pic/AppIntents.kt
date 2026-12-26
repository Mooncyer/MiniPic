package mini.pic

import android.content.Intent
import android.net.Uri

internal fun releasesIntent(): Intent = Intent(
    Intent.ACTION_VIEW, Uri.parse("https://github.com/Mooncyer/MiniPic/releases")
).addCategory(Intent.CATEGORY_BROWSABLE)
