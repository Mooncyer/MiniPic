package mini.pic

import android.content.Intent
import android.net.Uri

internal fun releasesIntent(): Intent = Intent(
    Intent.ACTION_VIEW, Uri.parse(S.UPDATES_URL)
).addCategory(Intent.CATEGORY_BROWSABLE)
