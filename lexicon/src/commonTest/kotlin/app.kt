@file:Suppress("ClassName", "ObjectPropertyName", "RemoveRedundantBackticks")

import kotlin.jvm.JvmName
import lexicon.* // https://github.com/thousandyears/Lexicon

public val `app`: L_app = L_app("app")

public class L_app(id: String) : L(id), I_app
public interface I_app : I
public val I_app.`document`: L_app_document get() = L_app_document("${`__`}.document")
@get:JvmName("K_app_document") public val K<I_app>.`document`: K<L_app_document> get() = K(`___`.`document`, `____`)
public val I_app.`screen`: L_app_screen get() = L_app_screen("${`__`}.screen")
@get:JvmName("K_app_screen") public val K<I_app>.`screen`: K<L_app_screen> get() = K(`___`.`screen`, `____`)
public class L_app_document(id: String) : L(id), I_app_document
public interface I_app_document : I
public val I_app_document.`editor`: L_app_document_editor get() = L_app_document_editor("${`__`}.editor")
@get:JvmName("K_app_document_editor") public val K<I_app_document>.`editor`: K<L_app_document_editor> get() = K(`___`.`editor`, `____`)
public val I_app_document.`title`: L_app_document_title get() = L_app_document_title("${`__`}.title")
@get:JvmName("K_app_document_title") public val K<I_app_document>.`title`: K<L_app_document_title> get() = K(`___`.`title`, `____`)
public class L_app_document_editor(id: String) : L(id), I_app_document_editor
public interface I_app_document_editor : I
public val I_app_document_editor.`text`: L_app_document_editor_text get() = L_app_document_editor_text("${`__`}.text")
@get:JvmName("K_app_document_editor_text") public val K<I_app_document_editor>.`text`: K<L_app_document_editor_text> get() = K(`___`.`text`, `____`)
public class L_app_document_editor_text(id: String) : L(id), I_app_document_editor_text
public interface I_app_document_editor_text : I
public class L_app_document_title(id: String) : L(id), I_app_document_title
public interface I_app_document_title : I
public class L_app_screen(id: String) : L(id), I_app_screen
public interface I_app_screen : I
public val I_app_screen.`home`: L_app_screen_home get() = L_app_screen_home("${`__`}.home")
@get:JvmName("K_app_screen_home") public val K<I_app_screen>.`home`: K<L_app_screen_home> get() = K(`___`.`home`, `____`)
public val I_app_screen.`settings`: L_app_screen_settings get() = L_app_screen_settings("${`__`}.settings")
@get:JvmName("K_app_screen_settings") public val K<I_app_screen>.`settings`: K<L_app_screen_settings> get() = K(`___`.`settings`, `____`)
public class L_app_screen_home(id: String) : L(id), I_app_screen_home
public interface I_app_screen_home : I_app_screen
public class L_app_screen_settings(id: String) : L(id), I_app_screen_settings
public interface I_app_screen_settings : I_app_screen
