package pw.barateza.hatch.shortcut

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShortcutRouteTest {

  @Test
  fun parsesValidLockedShortcutUri() {
    val id =
      ShortcutRoute.parseProfileId(
        action = ShortcutRoute.ACTION_OPEN_SHORTCUT,
        uriString = ShortcutRoute.uriString("prof-1234-abcd"),
      )
    assertEquals("prof-1234-abcd", id)
  }

  @Test
  fun rejectsMismatchedActionSchemeHostOrExtraPathSegments() {
    assertNull(ShortcutRoute.parseProfileId("android.intent.action.VIEW", "hatch://profile/abc"))
    assertNull(ShortcutRoute.parseProfileId(ShortcutRoute.ACTION_OPEN_SHORTCUT, "http://127.0.0.1:3080/"))
    assertNull(ShortcutRoute.parseProfileId(ShortcutRoute.ACTION_OPEN_SHORTCUT, "hatch://other/abc"))
    assertNull(ShortcutRoute.parseProfileId(ShortcutRoute.ACTION_OPEN_SHORTCUT, "hatch://profile/"))
    assertNull(ShortcutRoute.parseProfileId(ShortcutRoute.ACTION_OPEN_SHORTCUT, "hatch://profile/abc/extra"))
    assertNull(ShortcutRoute.parseProfileId(ShortcutRoute.ACTION_OPEN_SHORTCUT, "hatch://profile/abc?url=evil"))
    assertNull(ShortcutRoute.parseProfileId(ShortcutRoute.ACTION_OPEN_SHORTCUT, null))
  }
}
