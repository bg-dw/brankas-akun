package id.brankasakun

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.res.ColorStateList
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.InputMethodManager
import android.view.ContextThemeWrapper
import android.widget.FrameLayout
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.inputmethod.EditorInfo
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CredentialManagerCallback
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetCredentialResponse
import androidx.credentials.exceptions.ClearCredentialException
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.OAuthProvider
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private lateinit var store: VaultStore
    private lateinit var auth: FirebaseAuth
    private lateinit var credentialManager: CredentialManager
    // Executor terpisah: data/kripto, jaringan, dan pencarian tidak
    // saling memblokir (unduhan panjang tidak menahan simpan/buka/cari).
    private val dataExecutor = Executors.newSingleThreadExecutor()
    private val networkExecutor = Executors.newCachedThreadPool()
    private val searchExecutor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())

    /** Token generasi sesi; naik saat brankas dikunci/dihancurkan. */
    private val session = SessionGeneration()

    /** Dialog yang sedang tampil, ditutup semua saat brankas dikunci. */
    private val activeDialogs = mutableSetOf<AlertDialog>()

    /** Nilai terakhir yang disalin aplikasi ke clipboard. */
    private var lastCopiedValue: String? = null

    /** Update selesai diunduh saat terkunci, ditawarkan sesudah buka. */
    private var pendingDownloadedUpdate: Pair<AppUpdate, File>? = null

    private var vault: VaultFile? = null
    private var vaultKey: ByteArray? = null
    private var accounts: MutableList<AccountItem> = mutableListOf()
    private var searchQuery: String = ""
    // Indeks pencarian ternormalisasi, dibangun sekali per perubahan data
    // di thread latar; null berarti perlu dibangun ulang. Dibuang saat
    // brankas dikunci (clearSecrets) supaya tidak ada sisa data terbaca.
    @Volatile private var searchIndex: AccountSearchIndex? = null
    // Naik tiap pencarian baru; hasil generasi lama dibuang, tidak ditampilkan.
    private var searchGeneration = 0
    private var searchDebounce: Runnable? = null
    // Keadaan gulir daftar akun yang dipulihkan sesudah ganti tema.
    private var pendingListState: android.os.Parcelable? = null
    private var themeAnimating = false
    private var lastInteractionAt = System.currentTimeMillis()
    private var pausedAt: Long = 0
    private var suppressAutoLockUntil: Long = 0
    private var browserSignInInProgress = false
    // Penerima siaran layar mati: HP terkunci berarti brankas ikut
    // terkunci seketika, membuka lagi memerlukan PIN/master password.
    private val screenOffReceiver = object : BroadcastReceiver() {
        /**
         * Kunci brankas begitu layar HP mati, selama brankas sedang
         * terbuka. Rotasi dan dialog sistem sesaat tidak memicu siaran
         * ini, jadi tidak ikut mengunci.
         *
         * @param context konteks penerima siaran.
         * @param intent siaran yang diterima.
         */
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                // Juga saat pembukaan PIN/master masih berjalan: token
                // sesi naik sehingga hasilnya tidak membuka brankas.
                lockVault("Brankas dikunci karena HP terkunci.")
            }
        }
    }
    private var handlingPendingAuthResult = false
    private val signOutGate = GoogleSignOutGate()
    // Incremented on explicit sign-out so callbacks from an earlier auth
    // flow (e.g. a pending browser result) cannot act on the new session.
    private var authFlowGeneration = 0
    private var lastHandledPendingTask: Any? = null
    private var darkMode = false
    private val palette: Palette get() = Palette.of(darkMode)
    // Ukuran elemen terpilih dan densityDpi bawaan perangkat sebelum
    // diskalakan; skala selalu dihitung dari nilai bawaan ini.
    private var elementSize = ElementSize.BESAR
    private var baseDensityDpi = 0
    private var currentRoot: View? = null
    private var currentScreen: (() -> Unit)? = null
    // Penangan tombol Back layar yang sedang tampil; true berarti
    // kejadian sudah ditangani dan aplikasi tidak jadi keluar.
    private var currentBackHandler: (() -> Boolean)? = null
    // Centang recovery key setup; disimpan sebagai field supaya tidak
    // ter-reset saat layar dirender ulang (ganti tema/ukuran elemen).
    private var recoveryKeyChecked = false
    // Penjaga anti ketuk-ganda simpan akun (form/hapus/impor Excel).
    private var accountSaveInProgress = false
    // Satu pekerjaan modal sibuk pada satu waktu; ketukan kedua selama
    // modalnya masih ditunda tidak memulai pekerjaan yang sama lagi.
    private var busyInProgress = false
    // Keadaan masuk Google sedang berjalan + tombol pemicunya, untuk
    // penjaga ketuk-ganda dan tampilan memuat.
    private var googleSignInInProgress = false
    private var googleBusyButton: Button? = null
    private var googleBusyButtonText: String? = null
    private var googleGateButtons: List<Button> = emptyList()
    private var currentTab: String = "brankas"

    // Last window insets seen by any root. Caching them lets a re-rendered
    // screen (theme toggle / tab switch) start with the correct padding
    // immediately instead of flashing under the status bar, while the
    // OnApplyWindowInsetsListener on each new root keeps them current.
    private var insetTopPx = 0
    private var insetBottomPx = 0
    private var insetLeftPx = 0
    private var insetRightPx = 0
    private var insetImeBottomPx = 0

    private data class PendingSetup(
        val email: String,
        val masterPassword: CharArray,
        val pin: CharArray,
        val vaultKey: ByteArray,
        val recoveryKey: ByteArray
    )
    private var pendingSetup: PendingSetup? = null

    private data class PendingImport(
        val bytes: ByteArray,
        val importedVault: VaultFile,
        val importedKey: ByteArray,
        val importedAccounts: MutableList<AccountItem>
    )
    private var pendingImport: PendingImport? = null

    private data class PendingReset(
        val resetVault: VaultFile,
        val resetKey: ByteArray,
        val resetAccounts: MutableList<AccountItem>
    )
    private var pendingReset: PendingReset? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val uiPrefs = getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE)
        darkMode = uiPrefs.getBoolean(KEY_DARK, false)
        // Tangkap density bawaan sebelum diskalakan, lalu pasang ukuran
        // elemen tersimpan sebelum layar pertama dibangun.
        baseDensityDpi = resources.configuration.densityDpi
        elementSize = ElementSize.fromKey(uiPrefs.getString(KEY_ELEMENT_SIZE, null))
        applyElementSize()
        store = VaultStore(this)
        cleanupSharedCache()
        auth = FirebaseAuth.getInstance()
        credentialManager = CredentialManager.create(this)
        if (handlePendingAuthResult()) {
            showGoogleGate(
                existingVault = store.exists(),
                message = "Menyelesaikan login Google…"
            )
        } else {
            routeAfterGoogleSession()
        }
        handler.postDelayed(autoLockCheck, 30_000)
        registerScreenOffReceiver()
    }

    /**
     * Daftarkan penerima siaran layar mati selama activity hidup, supaya
     * mengunci HP langsung mengunci brankas juga. Bila proses aplikasi
     * mati saat layar mati, kunci vault memang sudah hilang dari memori
     * dan pembukaan berikutnya tetap melewati gerbang PIN/master.
     */
    private fun registerScreenOffReceiver() {
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(screenOffReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(screenOffReceiver, filter)
        }
    }

    override fun onDestroy() {
        session.invalidate()
        runCatching { unregisterReceiver(screenOffReceiver) }
        handler.removeCallbacksAndMessages(null)
        dataExecutor.shutdownNow()
        networkExecutor.shutdownNow()
        searchExecutor.shutdownNow()
        clearSecrets()
        super.onDestroy()
    }

    /**
     * Setiap sentuhan memperbarui waktu interaksi terakhir; ketukan di
     * luar form input yang sedang aktif melepas fokus dan menyembunyikan
     * keyboard. Kejadian sentuh tidak pernah ditelan di sini, jadi
     * tombol/daftar yang diketuk tetap berfungsi normal dan ketukan
     * pada input lain tetap memindahkan fokus ke input itu.
     *
     * @param ev kejadian sentuh yang masuk.
     * @return hasil penyaluran sentuh bawaan activity.
     */
    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean {
        lastInteractionAt = System.currentTimeMillis()
        if (ev != null && ev.action == MotionEvent.ACTION_DOWN) {
            dismissKeyboardIfTapOutside(currentFocus, ev.rawX, ev.rawY)
        }
        return super.dispatchTouchEvent(ev)
    }

    /**
     * Tombol Back mengikuti layar yang sedang tampil: form kembali ke
     * daftar, tab selain Brankas kembali ke tab Brankas, dan seterusnya
     * sesuai penangan yang dipasang layar itu. Tanpa penangan (atau
     * penangan menolak), perilaku bawaan sistem yang berlaku.
     */
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (currentBackHandler?.invoke() == true) return
        super.onBackPressed()
    }

    /**
     * Lepas fokus dan sembunyikan keyboard bila ketukan berada di luar
     * batas input yang sedang aktif. Dipakai layar utama maupun modal.
     *
     * @param focused view yang sedang memegang fokus, bila ada.
     * @param rawX koordinat X ketukan di layar.
     * @param rawY koordinat Y ketukan di layar.
     */
    private fun dismissKeyboardIfTapOutside(focused: View?, rawX: Float, rawY: Float) {
        val input = focused as? EditText ?: return
        val location = IntArray(2)
        input.getLocationOnScreen(location)
        val bounds = Rect(
            location[0], location[1],
            location[0] + input.width, location[1] + input.height
        )
        if (!bounds.contains(rawX.toInt(), rawY.toInt())) {
            input.clearFocus()
            hideKeyboard(input)
        }
    }

    /**
     * Sembunyikan keyboard lunak dari jendela view yang diberikan.
     *
     * @param view view pemilik jendela, biasanya input yang aktif.
     */
    private fun hideKeyboard(view: View) {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(view.windowToken, 0)
    }

    override fun onPause() {
        pausedAt = System.currentTimeMillis()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (vaultKey != null && pausedAt > 0 && System.currentTimeMillis() > suppressAutoLockUntil &&
            System.currentTimeMillis() - pausedAt > 3 * 60 * 1000
        ) {
            lockVault("Brankas dikunci otomatis.")
        }
        // If Android recreated this Activity while the browser/Custom Tab
        // sign-in was in progress, Firebase keeps the result pending here.
        if (vaultKey == null) handlePendingAuthResult()
    }

    private val autoLockCheck = object : Runnable {
        override fun run() {
            if (vaultKey != null && System.currentTimeMillis() > suppressAutoLockUntil &&
                System.currentTimeMillis() - lastInteractionAt > 5 * 60 * 1000
            ) {
                lockVault("Brankas dikunci otomatis.")
            }
            handler.postDelayed(this, 30_000)
        }
    }


    // ---------- Firebase / Google gate ----------
    private fun currentGoogleEmail(): String? = AuthGatePolicy.normalizeEmail(auth.currentUser?.email)

    /**
     * Arahkan ke gerbang Google, layar buka, atau setup sesuai sesi dan
     * vault lokal. Vault dibaca di thread latar; selama menunggu layar
     * terkunci netral yang tampil, bukan data akun sebelumnya.
     *
     * @param message pesan yang ditampilkan di layar tujuan, bila ada.
     */
    private fun routeAfterGoogleSession(message: String? = null) {
        clearSecrets()
        if (!store.exists()) {
            val email = currentGoogleEmail()
            if (email != null) showSetup(email) else showGoogleGate(existingVault = false, message = message)
            return
        }
        val token = session.current()
        val (rootView, layout) = root()
        hero(layout, "Brankas Akun", "Memuat…")
        if (message != null) layout.addView(chip(message))
        setScreen(rootView) { routeAfterGoogleSession(message) }
        dataExecutor.execute {
            val currentVault = runCatching { store.readVault() }.getOrNull()
            handler.post {
                if (!session.isCurrent(token) || isFinishing || isDestroyed) return@post
                if (currentVault == null) {
                    showGoogleGate(
                        existingVault = false,
                        message = "Brankas lokal tidak terbaca. Pulihkan dari backup."
                    )
                    return@post
                }
                vault = currentVault
                if (AuthGatePolicy.canProceedToVaultUnlock(currentGoogleEmail(), currentVault.email)) {
                    showUnlock(message)
                } else {
                    val sessionEmail = currentGoogleEmail()
                    showGoogleGate(
                        existingVault = true,
                        message = message ?: if (sessionEmail == null) {
                            "Gunakan akun Google pemilik brankas."
                        } else {
                            "Akun Google tidak cocok dengan brankas ini."
                        }
                    )
                }
            }
        }
    }

    private fun showGoogleGate(existingVault: Boolean, message: String? = null) {
        clearSecrets()
        val (rootView, layout) = root()
        hero(layout, "Selamat datang", "Masuk untuk membuka brankas")
        if (message != null) layout.addView(chip(message))
        val sessionEmail = currentGoogleEmail()
        if (sessionEmail != null) {
            val c = card(layout)
            c.addView(body(sessionEmail))
            linkButton(c, "Keluar dari akun Google") { confirmSignOutGoogle() }
        }
        val googleButton = button(layout, "Masuk dengan Google") { signInWithGoogle(it) }
        divider(layout, "atau")
        val browserButton = button(layout, "Masuk lewat browser", primary = false) {
            signInWithGoogleBrowser(it)
        }
        googleGateButtons = listOf(googleButton, browserButton)
        if (googleSignInInProgress) {
            googleGateButtons.forEach { setEnabledDimmed(it, false) }
        }
        layout.addView(footerNote("PIN/master password tetap diperlukan."))
        setScreen(rootView) { showGoogleGate(existingVault, message) }
    }

    /**
     * Tandai masuk Google sedang berjalan/selesai: kedua tombol gerbang
     * nonaktif selama berjalan dan tombol pemicunya menunjukkan keadaan
     * memuat, supaya ketukan ganda tidak memulai dua alur masuk.
     *
     * @param busy true selama alur masuk berjalan.
     * @param button tombol yang memicu alur, bila ada.
     */
    private fun setGoogleBusy(busy: Boolean, button: Button? = null) {
        googleSignInInProgress = busy
        if (busy) {
            googleBusyButton = button
            googleBusyButtonText = button?.text?.toString()
            button?.text = "Memuat…"
            googleGateButtons.forEach { setEnabledDimmed(it, false) }
        } else {
            googleBusyButton?.let { busyButton ->
                googleBusyButtonText?.let { busyButton.text = it }
            }
            googleBusyButton = null
            googleBusyButtonText = null
            googleGateButtons.forEach { setEnabledDimmed(it, true) }
        }
    }

    /**
     * Minta konfirmasi sebelum keluar dari akun Google atas ketukan
     * pengguna; jalur internal yang memang harus keluar langsung tetap
     * memakai [signOutGoogle] tanpa bertanya.
     */
    private fun confirmSignOutGoogle() {
        dialogBuilder()
            .setTitle("Keluar dari akun Google?")
            .setMessage(
                "Brankas ikut terkunci. Untuk membuka lagi, masuk kembali " +
                    "dengan akun Google pemilik brankas, lalu PIN/master password."
            )
            .setNegativeButton("Batal", null)
            .setPositiveButton("Keluar") { _, _ -> signOutGoogle() }
            .show()
    }

    private fun signInWithGoogle(button: Button? = null) {
        if (googleSignInInProgress) return
        val webClientId = runCatching { getString(R.string.default_web_client_id) }.getOrNull()
        if (webClientId.isNullOrBlank()) {
            infoDialog("Konfigurasi belum lengkap", "Konfigurasi login Google belum lengkap.")
            return
        }
        setGoogleBusy(true, button)
        val googleIdOption = GetGoogleIdOption.Builder()
            .setFilterByAuthorizedAccounts(false)
            .setServerClientId(webClientId)
            .setAutoSelectEnabled(false)
            .build()
        val request = GetCredentialRequest.Builder()
            .addCredentialOption(googleIdOption)
            .build()
        val mainExecutor = Executor { command -> handler.post(command) }
        credentialManager.getCredentialAsync(
            this,
            request,
            null,
            mainExecutor,
            object : CredentialManagerCallback<GetCredentialResponse, GetCredentialException> {
                override fun onResult(result: GetCredentialResponse) {
                    handleGoogleCredential(result)
                }

                override fun onError(e: GetCredentialException) {
                    setGoogleBusy(false)
                    when (e) {
                        is NoCredentialException -> showNoGoogleAccountDialog()
                        is GetCredentialCancellationException -> toast("Masuk dengan Google dibatalkan.")
                        else -> toast("Login Google gagal. Coba lewat browser.")
                    }
                }
            }
        )
    }

    private fun handleGoogleCredential(result: GetCredentialResponse) {
        val credential = result.credential
        if (credential.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
            setGoogleBusy(false)
            toast("Login Google gagal. Coba lagi.")
            return
        }
        val googleCredential = runCatching { GoogleIdTokenCredential.createFrom(credential.data) }.getOrNull()
        val idToken = googleCredential?.idToken
        if (idToken.isNullOrBlank()) {
            setGoogleBusy(false)
            toast("Login Google gagal. Coba lagi.")
            return
        }
        val firebaseCredential = GoogleAuthProvider.getCredential(idToken, null)
        auth.signInWithCredential(firebaseCredential).addOnCompleteListener(this) { task ->
            if (task.isSuccessful) {
                handleFirebaseSignInSuccess()
            } else {
                setGoogleBusy(false)
                toast("Login Google gagal. Periksa koneksi, lalu coba lagi.")
            }
        }
    }

    private fun showNoGoogleAccountDialog() {
        if (isFinishing || isDestroyed) return
        dialogBuilder()
            .setTitle("Akun Google tidak ditemukan")
            .setMessage("Tambahkan akun Google di Pengaturan Android, atau masuk lewat browser.")

            .setPositiveButton("Masuk lewat browser") { _, _ -> signInWithGoogleBrowser() }
            .setNegativeButton("Nanti saja", null)
            .show()
    }

    private fun signInWithGoogleBrowser(button: Button? = null) {
        if (googleSignInInProgress || browserSignInInProgress) {
            toast("Login Google sedang berjalan.")
            return
        }
        // A pending result means a previous browser flow already finished
        // while this Activity was recreated; consume it instead of starting
        // a second flow. After an explicit sign-out, a stale pending result
        // is suppressed and must not be consumed here.
        if (signOutGate.shouldHandlePendingAuthResult() && handlePendingAuthResult()) return

        // The user explicitly asked to sign in again, so the pending result
        // of this new browser flow may be handled when it returns.
        val wasSuppressed = !signOutGate.shouldHandlePendingAuthResult()
        signOutGate.beginExplicitBrowserSignIn()
        browserSignInInProgress = true
        setGoogleBusy(true, button)
        toast("Membuka login Google…")
        try {
            val provider = OAuthProvider.newBuilder("google.com")
                .addCustomParameter("prompt", "select_account")
                .setScopes(listOf("openid", "email", "profile"))
                .build()
            val generation = authFlowGeneration
            auth.startActivityForSignInWithProvider(this, provider)
                .addOnCompleteListener(this) { task ->
                    // Ignore completion of a flow superseded by sign-out.
                    if (generation != authFlowGeneration) {
                        setGoogleBusy(false)
                        return@addOnCompleteListener
                    }
                    browserSignInInProgress = false
                    if (task.isSuccessful) {
                        handleFirebaseSignInSuccess()
                    } else {
                        handleBrowserSignInFailure(task.exception)
                    }
                }
        } catch (e: Exception) {
            browserSignInInProgress = false
            if (wasSuppressed) signOutGate.restorePendingAuthSuppression()
            handleBrowserSignInFailure(e)
        }
    }

    private fun handlePendingAuthResult(): Boolean {
        // After an explicit sign-out, never let a stale pending browser
        // result sign the user back in.
        if (!signOutGate.shouldHandlePendingAuthResult()) return false
        if (handlingPendingAuthResult) return true
        val pendingTask = auth.pendingAuthResult ?: return false
        // The same completed task can be returned again on later resumes;
        // handle each pending task only once in this Activity instance.
        if (pendingTask === lastHandledPendingTask) return false
        lastHandledPendingTask = pendingTask
        handlingPendingAuthResult = true
        setGoogleBusy(true)
        val generation = authFlowGeneration
        pendingTask.addOnCompleteListener(this) { task ->
            handlingPendingAuthResult = false
            // Ignore results from before an explicit sign-out.
            if (generation != authFlowGeneration) {
                setGoogleBusy(false)
                return@addOnCompleteListener
            }
            browserSignInInProgress = false
            if (task.isSuccessful) {
                handleFirebaseSignInSuccess()
            } else {
                handleBrowserSignInFailure(task.exception)
            }
        }
        return true
    }

    private fun handleFirebaseSignInSuccess() {
        setGoogleBusy(false)
        // A fresh sign-in re-arms the sign-out guard and lifts suppression.
        signOutGate.onSignInSuccess()
        val email = currentGoogleEmail()
        if (email == null) {
            toast("Email akun Google tidak tersedia.")
            signOutGoogle()
        } else {
            toast("Masuk sebagai $email")
            routeAfterGoogleSession()
        }
    }

    private fun handleBrowserSignInFailure(exception: Exception?) {
        setGoogleBusy(false)
        if (isFinishing || isDestroyed) return
        val errorCode = (exception as? FirebaseAuthException)?.errorCode
        val cancelled = errorCode == "ERROR_WEB_CONTEXT_CANCELED" ||
            exception?.message?.contains("cancel", ignoreCase = true) == true
        if (cancelled) {
            infoDialog("Dibatalkan", "Login Google lewat browser dibatalkan.")
            return
        }
        dialogBuilder()
            .setTitle("Login browser gagal")
            .setMessage("Periksa koneksi internet, lalu coba lagi.")

            .setPositiveButton("Coba lagi lewat browser") { _, _ -> signInWithGoogleBrowser() }
            .setNegativeButton("Nanti saja", null)
            .show()
    }

    private fun signOutGoogle() {
        // Guard against double taps / repeated sign-out processing.
        if (!signOutGate.tryBeginSignOut()) return
        // Invalidate callbacks from any earlier auth flow so a stale pending
        // browser result cannot sign the user back in after this sign-out.
        authFlowGeneration++
        browserSignInInProgress = false
        handlingPendingAuthResult = false
        setGoogleBusy(false)
        clearSecrets()
        auth.signOut()
        // Navigate immediately and deterministically. Do NOT wait for
        // clearCredentialStateAsync: on some devices its callback is slow or
        // never returns, which left the old page on screen looking frozen.
        routeAfterGoogleSession("Sudah keluar. Brankas dikunci.")
        // Best-effort cleanup in the background. Its callback must not
        // navigate again, show late dialogs, or revive the session.
        runCatching {
            val mainExecutor = Executor { command -> handler.post(command) }
            credentialManager.clearCredentialStateAsync(
                ClearCredentialStateRequest(),
                null,
                mainExecutor,
                object : CredentialManagerCallback<Void?, ClearCredentialException> {
                    override fun onResult(result: Void?) {
                        // Intentionally ignored: UI already routed above.
                    }

                    override fun onError(e: ClearCredentialException) {
                        // Intentionally ignored: Firebase session is already
                        // signed out and the vault is already locked.
                    }
                }
            )
        }
    }

    // ---------- UI helpers (clean blue/white theme, dark variant) ----------
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, radius: Int = 24, strokeColor: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
            if (strokeColor != null) setStroke(dp(1), strokeColor)
        }

    private fun gradient(radius: Int = 30): GradientDrawable =
        GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(palette.accent2, palette.accent)
        ).apply { cornerRadius = dp(radius).toFloat() }

    private fun applySystemBars() {
        // Startup-defensive: system-bar styling is cosmetic and must never
        // be able to force-close the app on an OEM Android build. All calls
        // go through AndroidX compat APIs (no direct API 30+ class
        // references such as WindowInsets.Type / WindowInsetsController in
        // this Activity), and any failure simply leaves the theme defaults.
        runCatching {
            WindowCompat.setDecorFitsSystemWindows(window, false)
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT
            val controller = WindowInsetsControllerCompat(window, window.decorView)
            controller.isAppearanceLightStatusBars = !darkMode
            controller.isAppearanceLightNavigationBars = !darkMode
        }
    }

    /**
     * Pasang layar yang sedang tampil beserta render ulangnya dan
     * penangan tombol Back-nya.
     *
     * @param view akar layar.
     * @param back penangan Back layar ini; null berarti perilaku bawaan.
     * @param rerender render ulang layar yang sama (ganti tema/ukuran).
     */
    private fun setScreen(
        view: View,
        back: (() -> Boolean)? = null,
        rerender: () -> Unit
    ) {
        currentRoot = view
        currentScreen = rerender
        currentBackHandler = back
        setContentView(view)
        applySystemBars()
    }

    /**
     * Apakah animasi diizinkan pengaturan sistem; skala durasi animator
     * 0 berarti pengguna mematikan animasi dan animasi modal/reveal
     * tema harus dilewati.
     *
     * @return true bila animasi boleh jalan.
     */
    private fun animationsEnabled(): Boolean =
        android.provider.Settings.Global.getFloat(
            contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        ) != 0f

    /**
     * Lapisan ripple/keadaan tertekan untuk kontrol kustom dan tombol,
     * dipasang sebagai foreground dengan masker membulat mengikuti
     * bentuk kontrolnya.
     *
     * @param radiusDp radius sudut masker dalam dp.
     * @param color warna dasar ripple.
     * @return drawable ripple siap pasang sebagai foreground.
     */
    private fun rippleForeground(radiusDp: Int, color: Int = palette.accent): RippleDrawable {
        val rippleColor = Color.argb(
            56, Color.red(color), Color.green(color), Color.blue(color)
        )
        return RippleDrawable(
            ColorStateList.valueOf(rippleColor),
            null,
            rounded(Color.WHITE, radiusDp)
        )
    }

    /**
     * Aktif/nonaktifkan kontrol; keadaan nonaktif sekaligus diturunkan
     * kepekatannya supaya terlihat tidak bisa diketuk.
     *
     * @param view kontrol yang diubah.
     * @param enabled true bila kontrol aktif.
     */
    private fun setEnabledDimmed(view: View, enabled: Boolean) {
        view.isEnabled = enabled
        view.alpha = if (enabled) 1f else 0.55f
    }

    /**
     * Tandai teks sebagai judul untuk teknologi bantu (TalkBack).
     *
     * @param view teks judul.
     * @return teks yang sama, untuk dirangkai.
     */
    private fun markHeading(view: TextView): TextView =
        view.also { ViewCompat.setAccessibilityHeading(it, true) }

    /**
     * Simpan posisi gulir daftar akun yang sedang tampil, untuk
     * dipulihkan saat daftar ditampilkan lagi (simpan/hapus/ganti tab).
     * Tidak melakukan apa-apa bila daftar tidak sedang tampil, supaya
     * posisi tersimpan sebelumnya tidak hilang.
     */
    private fun captureListState() {
        (currentRoot?.findViewWithTag<RecyclerView>(TAG_ACCOUNT_LIST)?.layoutManager
            as? LinearLayoutManager)?.let { pendingListState = it.onSaveInstanceState() }
    }

    /**
     * Rangkai tombol aksi keyboard antar-field: Next berpindah ke field
     * berikutnya, Done/Go di field terakhir memicu aksi utama layar.
     *
     * @param fields field berurutan dari atas ke bawah.
     * @param action aksi utama yang dipicu Done/Go di field terakhir.
     */
    private fun chainIme(fields: List<EditText>, action: () -> Unit) {
        fields.forEach { if (it.id == View.NO_ID) it.id = View.generateViewId() }
        fields.forEachIndexed { index, field ->
            if (index < fields.lastIndex) {
                field.imeOptions = EditorInfo.IME_ACTION_NEXT
                field.nextFocusForwardId = fields[index + 1].id
            } else {
                field.imeOptions = EditorInfo.IME_ACTION_DONE or
                    EditorInfo.IME_FLAG_NO_ENTER_ACTION
                field.setOnEditorActionListener { _, actionId, _ ->
                    if (actionId == EditorInfo.IME_ACTION_DONE ||
                        actionId == EditorInfo.IME_ACTION_GO
                    ) {
                        action()
                        true
                    } else {
                        false
                    }
                }
            }
        }
    }

    /**
     * Laporkan field yang tidak valid: pesan tampil dan fokus pindah ke
     * field yang salah supaya langsung bisa diperbaiki.
     *
     * @param field field yang salah.
     * @param message pesan kesalahan untuk pengguna.
     */
    private fun invalidField(field: EditText, message: String) {
        toast(message)
        field.requestFocus()
        field.setSelection(field.text.length)
    }

    /**
     * Petunjuk syarat master password di bawah field-nya.
     *
     * @param layout kolom konten tempat petunjuk ditambahkan.
     */
    private fun masterPasswordHint(layout: LinearLayout) {
        layout.addView(TextView(this).apply {
            text = "Minimal 12 karakter, campur 3 jenis: huruf kecil, " +
                "huruf besar, angka, atau simbol."
            textSize = 13f
            setTextColor(palette.muted)
            setPadding(dp(6), 0, dp(6), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = -dp(6); bottomMargin = dp(12) }
        })
    }

    private fun collectInputs(view: View?, out: MutableList<Pair<String, String>>) {
        if (view is EditText) out.add((view.hint?.toString() ?: "") to view.text.toString())
        if (view is ViewGroup) for (i in 0 until view.childCount) collectInputs(view.getChildAt(i), out)
    }

    private fun restoreInputs(view: View?, values: MutableList<Pair<String, String>>) {
        if (view is EditText) {
            val idx = values.indexOfFirst { it.first == (view.hint?.toString() ?: "") }
            if (idx >= 0) {
                val v = values.removeAt(idx).second
                if (v.isNotEmpty() && view.text.toString() != v) view.setText(v)
            }
        }
        if (view is ViewGroup) for (i in 0 until view.childCount) restoreInputs(view.getChildAt(i), values)
    }

    /**
     * Pasang skala ukuran elemen terpilih ke density layar. Semua ukuran
     * UI dibangun dari dp/sp, jadi satu skala ini mengubah card, tombol,
     * input, teks, radius, dan jarak sekaligus, termasuk dialog yang
     * dibuat sesudahnya. Dihitung selalu dari density bawaan perangkat.
     */
    private fun applyElementSize() {
        if (baseDensityDpi <= 0) return
        val config = android.content.res.Configuration(resources.configuration)
        config.densityDpi = scaledDensityDpi(baseDensityDpi, elementSize)
        @Suppress("DEPRECATION")
        resources.updateConfiguration(config, resources.displayMetrics)
    }

    /**
     * Render ulang layar yang sedang tampil sambil mempertahankan isi
     * input, posisi gulir daftar akun, dan keadaan brankas terbuka.
     * Dipakai sesudah ganti ukuran elemen supaya berlaku langsung.
     */
    private fun rerenderPreservingState() {
        val saved = mutableListOf<Pair<String, String>>()
        collectInputs(currentRoot, saved)
        (currentRoot?.findViewWithTag<RecyclerView>(TAG_ACCOUNT_LIST)?.layoutManager
            as? LinearLayoutManager)?.let { pendingListState = it.onSaveInstanceState() }
        currentScreen?.invoke()
        restoreInputs(currentRoot, saved)
    }

    /**
     * Ganti ukuran elemen, simpan pilihannya, dan terapkan langsung
     * tanpa restart. Pilihan yang sama dengan yang berlaku diabaikan.
     *
     * @param size pilihan ukuran baru dari pengaturan.
     */
    private fun setElementSize(size: ElementSize) {
        if (size == elementSize) return
        elementSize = size
        getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_ELEMENT_SIZE, size.key).apply()
        applyElementSize()
        rerenderPreservingState()
    }

    /**
     * Ganti tema gelap/terang dengan circular reveal dari tombol switch
     * di kanan atas: tampilan lama difoto (snapshot bitmap), tema baru
     * dirender di bawahnya, lalu foto lama menyusut melingkar menuju
     * posisi tombol sehingga tema baru terlihat menyebar dari kanan
     * atas ke seluruh layar (±400 ms).
     * Keadaan layar dipertahankan: isi input dipulihkan, posisi gulir
     * daftar akun disimpan/dipulihkan, brankas tetap terbuka. Bila
     * snapshot gagal, jatuh ke ganti tema langsung seperti sebelumnya.
     *
     * @param from tombol switch tema, pusat lingkaran reveal.
     */
    private fun toggleDarkMode(from: View? = null) {
        if (themeAnimating) return
        val root = currentRoot
        val decor = window.decorView as? ViewGroup
        // Tangkap pusat tombol switch SEBELUM render ulang: sesudah layar
        // diganti, tombol lama lepas dari window dan getLocationInWindow
        // mengembalikan (0,0) sehingga animasi menyebar dari kiri atas.
        // Tombol switch selalu di kanan atas; itu pula cadangannya bila
        // posisi tombol tidak terbaca.
        val decorLocation = IntArray(2).also { decor?.getLocationInWindow(it) }
        val revealCenter: Pair<Int, Int>? = if (from != null && from.isAttachedToWindow) {
            val location = IntArray(2).also { from.getLocationInWindow(it) }
            (location[0] - decorLocation[0] + from.width / 2) to
                (location[1] - decorLocation[1] + from.height / 2)
        } else null
        val snapshot = if (animationsEnabled() && root != null && root.width > 0 && root.height > 0) {
            runCatching {
                android.graphics.Bitmap.createBitmap(
                    root.width, root.height, android.graphics.Bitmap.Config.ARGB_8888
                ).also { root.draw(android.graphics.Canvas(it)) }
            }.getOrNull()
        } else null

        // Simpan keadaan yang harus selamat melewati render ulang.
        val saved = mutableListOf<Pair<String, String>>()
        collectInputs(root, saved)
        (root?.findViewWithTag<RecyclerView>(TAG_ACCOUNT_LIST)?.layoutManager
            as? LinearLayoutManager)?.let { pendingListState = it.onSaveInstanceState() }

        darkMode = !darkMode
        getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_DARK, darkMode).apply()
        currentScreen?.invoke()
        restoreInputs(currentRoot, saved)

        if (snapshot == null || decor == null || !animationsEnabled()) {
            snapshot?.recycle()
            return
        }
        val overlay = ThemeRevealOverlay(this, snapshot)
        decor.addView(
            overlay,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        // Pusat lingkaran = tombol switch di kanan atas; cadangan pojok
        // kanan atas bila tombol tidak terbaca posisinya.
        val cx = revealCenter?.first ?: (decor.width - dp(48))
        val cy = revealCenter?.second ?: (insetTopPx + dp(48))
        val endRadius = kotlin.math.hypot(
            maxOf(cx, decor.width - cx).toDouble(),
            maxOf(cy, decor.height - cy).toDouble()
        ).toFloat()
        themeAnimating = true
        // Lingkaran penghapus membesar DARI tombol, jadi tema baru
        // menyebar dari kanan atas ke seluruh layar. (Circular reveal
        // menyusut pada overlay lama arahnya terbalik: tema baru muncul
        // dari sudut terjauh lebih dulu.)
        val animator = android.animation.ValueAnimator.ofFloat(0f, endRadius).apply {
            duration = 400
            interpolator = android.view.animation.AccelerateDecelerateInterpolator()
            addUpdateListener { overlay.eraseCircle(cx.toFloat(), cy.toFloat(), it.animatedValue as Float) }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                /** Lepas overlay dan bebaskan bitmap sesudah animasi. */
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    decor.removeView(overlay)
                    overlay.release()
                    themeAnimating = false
                }

                /** Sama seperti selesai, bila animasi dibatalkan sistem. */
                override fun onAnimationCancel(animation: android.animation.Animator) {
                    decor.removeView(overlay)
                    overlay.release()
                    themeAnimating = false
                }
            })
        }
        overlay.post { animator.start() }
    }

    private fun themeToggle(): View {
        val size = dp(48)
        val box = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(size, size)
            background = rounded(palette.surface, 16, palette.border)
            elevation = dp(3).toFloat()
            isClickable = true; isFocusable = true
            contentDescription = if (darkMode) "Ganti ke mode terang" else "Ganti ke mode gelap"
            foreground = rippleForeground(16)
            setOnClickListener { toggleDarkMode(it) }
        }
        box.addView(IconView(this, if (darkMode) "sun" else "moon", palette.text).apply {
            layoutParams = FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER)
        })
        return box
    }

    private fun logoSquircle(sizeDp: Int): View {
        val box = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
            background = rounded(palette.surface, (sizeDp * 0.32f).toInt(), palette.border)
            elevation = dp(8).toFloat()
        }
        val inner = (sizeDp * 0.72f).toInt()
        box.addView(LogoView(this).apply {
            layoutParams = FrameLayout.LayoutParams(dp(inner), dp(inner), Gravity.CENTER)
        })
        return box
    }

    /**
     * Applies the cached system-bar insets to [layout] (and to the floating
     * bottom nav inside [frame], when present). Padding is always computed
     * from fixed base values plus the current insets, so re-applying after a
     * theme/tab re-render can never accumulate double padding.
     */
    private fun applyRootInsets(
        frame: FrameLayout,
        layout: LinearLayout,
        sidePadDp: Int,
        hasBottomNav: Boolean
    ) {
        val bottomPadding = if (hasBottomNav) {
            // Nav bar height + its bottom margin + a breathing gap, lifted
            // above the navigation bar; the keyboard wins when it is taller.
            maxOf(
                dp(BOTTOM_NAV_HEIGHT_DP + BOTTOM_NAV_MARGIN_DP + 16) + insetBottomPx,
                insetImeBottomPx + dp(24)
            )
        } else {
            dp(36) + maxOf(insetBottomPx, insetImeBottomPx)
        }
        val left = dp(sidePadDp) + insetLeftPx
        val top = insetTopPx + dp(CONTENT_TOP_EXTRA_DP)
        val right = dp(sidePadDp) + insetRightPx
        if (layout.paddingLeft != left || layout.paddingTop != top ||
            layout.paddingRight != right || layout.paddingBottom != bottomPadding
        ) {
            layout.setPadding(left, top, right, bottomPadding)
        }
        val nav = frame.findViewWithTag<View>(TAG_BOTTOM_NAV)
        val params = nav?.layoutParams as? FrameLayout.LayoutParams
        val navMargin = dp(BOTTOM_NAV_MARGIN_DP) + insetBottomPx
        if (nav != null && params != null && params.bottomMargin != navMargin) {
            params.bottomMargin = navMargin
            nav.layoutParams = params
        }
    }

    /**
     * Akar layar: bingkai + dekorasi + kolom konten dengan padding inset.
     *
     * @param hasBottomNav true bila layar memakai navigasi bawah melayang.
     * @param scrollable true membungkus konten ScrollView; false membuat
     *   kolom setinggi layar supaya RecyclerView di dalamnya mendaur ulang
     *   baris (di dalam ScrollView semua baris terukur sekaligus = berat).
     * @return pasangan bingkai akar dan kolom konten.
     */
    private fun root(hasBottomNav: Boolean = false, scrollable: Boolean = true): Pair<View, LinearLayout> {
        val frame = FrameLayout(this).apply { setBackgroundColor(palette.bg) }
        frame.addView(
            DecorView(this, palette),
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        val scroll = if (scrollable) ScrollView(this).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_NEVER
        } else null
        val widthDp = resources.displayMetrics.widthPixels / resources.displayMetrics.density
        val sidePad = if (widthDp > 600) ((widthDp - 520) / 2).toInt().coerceAtLeast(24) else 24
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        // Start from the last known insets (no flash under the status bar on
        // re-render), then keep them exact via the insets listener.
        applyRootInsets(frame, layout, sidePad, hasBottomNav)
        ViewCompat.setOnApplyWindowInsetsListener(frame) { _, insets ->
            // Compat insets only; guarded so a broken OEM insets dispatch
            // falls back to the fixed safe padding instead of crashing.
            runCatching {
                val bars = insets.getInsets(
                    WindowInsetsCompat.Type.statusBars() or
                        WindowInsetsCompat.Type.navigationBars() or
                        WindowInsetsCompat.Type.displayCutout()
                )
                val imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
                if (bars.top != insetTopPx || bars.bottom != insetBottomPx ||
                    bars.left != insetLeftPx || bars.right != insetRightPx ||
                    imeBottom != insetImeBottomPx
                ) {
                    insetTopPx = bars.top
                    insetBottomPx = bars.bottom
                    insetLeftPx = bars.left
                    insetRightPx = bars.right
                    insetImeBottomPx = imeBottom
                    applyRootInsets(frame, layout, sidePad, hasBottomNav)
                }
            }
            insets
        }
        if (scroll != null) {
            scroll.addView(
                layout,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            )
            frame.addView(
                scroll,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            )
        } else {
            frame.addView(
                layout,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            )
        }
        return frame to layout
    }

    /** Top row: small logo + app name + theme toggle. */
    private fun header(layout: LinearLayout) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val logoBox = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            background = rounded(palette.surface, 14, palette.border)
            elevation = dp(3).toFloat()
        }
        logoBox.addView(LogoView(this).apply {
            layoutParams = FrameLayout.LayoutParams(dp(32), dp(32), Gravity.CENTER)
        })
        row.addView(logoBox)
        row.addView(TextView(this).apply {
            text = "Brankas Akun"
            textSize = 17f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.text)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { leftMargin = dp(12) }
        })
        row.addView(themeToggle())
        layout.addView(row)
    }

    /** Centered hero like the reference: toggle, big logo, title, subtitle. */
    private fun hero(layout: LinearLayout, text: String, subtitle: String? = null) {
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        top.addView(themeToggle())
        layout.addView(top)
        layout.addView(Space(dp(18)))
        layout.addView(logoSquircle(118))
        layout.addView(markHeading(TextView(this).apply {
            this.text = text
            textSize = 34f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.text)
            gravity = Gravity.CENTER
            setPadding(0, dp(26), 0, dp(4))
        }))
        if (subtitle != null) layout.addView(TextView(this).apply {
            this.text = subtitle
            textSize = 15f
            letterSpacing = 0.04f
            setTextColor(palette.muted)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(22))
        })
    }

    private fun Space(heightDp: Int): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(heightDp))
    }

    private fun title(layout: LinearLayout, text: String, subtitle: String? = null) {
        header(layout)
        layout.addView(markHeading(TextView(this).apply {
            this.text = text
            textSize = 30f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.text)
            setPadding(0, dp(24), 0, dp(4))
        }))
        if (subtitle != null) layout.addView(TextView(this).apply {
            this.text = subtitle
            textSize = 15f
            setTextColor(palette.muted)
            setPadding(0, 0, 0, dp(16))
        })
    }

    private fun body(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 15f
        setTextColor(palette.muted)
        setLineSpacing(0f, 1.15f)
        setPadding(0, dp(2), 0, dp(8))
    }

    private fun footerNote(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 13f
        setTextColor(palette.muted)
        gravity = Gravity.CENTER
        setPadding(0, dp(18), 0, 0)
    }

    private fun chip(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 14f
        setTextColor(palette.accentText)
        gravity = Gravity.CENTER
        background = rounded(palette.chip, 18)
        setPadding(dp(16), dp(10), dp(16), dp(10))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(14) }
    }

    private fun divider(layout: LinearLayout, text: String) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(14), 0, dp(6))
        }
        fun line() = View(this).apply {
            setBackgroundColor(palette.border)
            layoutParams = LinearLayout.LayoutParams(0, dp(1), 1f)
        }
        row.addView(line())
        row.addView(TextView(this).apply {
            this.text = text.uppercase()
            textSize = 12f; letterSpacing = 0.18f
            setTextColor(palette.muted)
            setPadding(dp(14), 0, dp(14), 0)
        })
        row.addView(line())
        layout.addView(row)
    }

    private fun label(layout: LinearLayout, text: String) {
        layout.addView(TextView(this).apply {
            this.text = text
            textSize = 13f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.muted)
            setPadding(dp(6), dp(14), 0, dp(6))
        })
    }

    /**
     * Kolom input berikon dalam kartu membulat; password/PIN dapat tombol
     * mata, dan [clearable] menambah ikon × penghapus isi (untuk pencarian)
     * yang muncul saat ada teks dan menyembunyikan keyboard saat diketuk.
     *
     * @param layout kolom konten tempat input ditambahkan.
     * @param hint teks petunjuk saat kosong.
     * @param value isi awal.
     * @param password true untuk input password bertombol mata.
     * @param pin true untuk input PIN angka bertombol mata.
     * @param email true untuk keyboard email.
     * @param multiline true untuk input banyak baris.
     * @param icon jenis ikon kiri; null memilih otomatis dari jenis input.
     * @param clearable true menampilkan ikon × saat isi tidak kosong.
     * @param sensitive true untuk isian rahasia non-password (recovery key)
     *   yang tidak boleh disentuh autofill.
     * @return EditText yang dibuat.
     */
    private fun input(
        layout: LinearLayout,
        hint: String,
        value: String = "",
        password: Boolean = false,
        pin: Boolean = false,
        email: Boolean = false,
        multiline: Boolean = false,
        icon: String? = null,
        clearable: Boolean = false,
        sensitive: Boolean = false
    ): EditText {
        val iconKind = icon ?: when {
            pin -> "key"
            password -> "lock"
            email -> "mail"
            else -> "user"
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(palette.surface, 22, palette.border)
            elevation = dp(2).toFloat()
            setPadding(dp(18), dp(4), dp(10), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
            minimumHeight = dp(62)
        }
        container.addView(IconView(this, iconKind, palette.muted).apply {
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)).apply { rightMargin = dp(14) }
        })
        val edit = EditText(this).apply {
            this.hint = hint
            setText(value)
            textSize = 16f
            setBackgroundColor(Color.TRANSPARENT)
            setTextColor(palette.text)
            setHintTextColor(palette.muted)
            setPadding(0, dp(12), 0, dp(12))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            inputType = when {
                pin -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
                password -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                email -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
                multiline -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                else -> InputType.TYPE_CLASS_TEXT
            }
            if (multiline) minLines = 3
            if (password || pin || sensitive) {
                // Password/PIN/master/recovery tidak pernah ditawarkan
                // atau diisi layanan autofill.
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            }
        }
        container.addView(edit)
        if (password || pin) {
            var visible = false
            val eyeBox = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
                isClickable = true; isFocusable = true
                foreground = rippleForeground(24)
            }
            fun renderEye() {
                eyeBox.contentDescription = when {
                    pin && visible -> "Sembunyikan PIN"
                    pin -> "Tampilkan PIN"
                    visible -> "Sembunyikan password"
                    else -> "Tampilkan password"
                }
                eyeBox.removeAllViews()
                eyeBox.addView(IconView(this, if (visible) "eye" else "eyeOff", palette.muted).apply {
                    layoutParams = FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER)
                })
            }
            renderEye()
            eyeBox.setOnClickListener {
                visible = !visible
                edit.inputType = when {
                    pin && visible -> InputType.TYPE_CLASS_NUMBER
                    pin -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
                    visible -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                    else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                }
                edit.setSelection(edit.text.length)
                renderEye()
            }
            container.addView(eyeBox)
        }
        if (clearable) {
            // Ikon × di chip lingkaran; area ketuk 48dp, muncul hanya saat
            // ada teks. Diketuk: isi kosong (daftar kembali penuh lewat
            // watcher pencarian), fokus lepas, keyboard hilang.
            val clearBox = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
                isClickable = true; isFocusable = true
                foreground = rippleForeground(24)
                contentDescription = "Hapus pencarian"
                visibility = if (value.isEmpty()) View.GONE else View.VISIBLE
            }
            val chip = FrameLayout(this).apply {
                layoutParams = FrameLayout.LayoutParams(dp(34), dp(34), Gravity.CENTER)
                background = rounded(palette.surfaceAlt, 17)
            }
            chip.addView(IconView(this, "close", palette.muted).apply {
                layoutParams = FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER)
            })
            clearBox.addView(chip)
            clearBox.setOnClickListener {
                edit.setText("")
                edit.clearFocus()
                hideKeyboard(edit)
            }
            edit.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    clearBox.visibility =
                        if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
                }
                override fun afterTextChanged(s: Editable?) {}
            })
            container.addView(clearBox)
        }
        layout.addView(container)
        return edit
    }

    private fun button(
        layout: LinearLayout,
        text: String,
        primary: Boolean = true,
        danger: Boolean = false,
        action: (Button) -> Unit
    ): Button {
        val b = Button(this).apply {
            this.text = if (primary && !danger) "$text  →" else text
            textSize = 16f
            minHeight = dp(58)
            isAllCaps = false
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(
                when {
                    danger -> palette.danger
                    primary -> Color.WHITE
                    else -> palette.accentText
                }
            )
            background = when {
                danger -> rounded(palette.dangerSurface, 30)
                primary -> gradient(30)
                else -> rounded(palette.surface, 30, palette.border)
            }
            elevation = if (primary && !danger) dp(6).toFloat() else dp(2).toFloat()
            stateListAnimator = null
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6); bottomMargin = dp(6) }
            foreground = rippleForeground(
                30,
                when {
                    danger -> palette.danger
                    primary -> Color.WHITE
                    else -> palette.accent
                }
            )
            setOnClickListener { action(this) }
        }
        layout.addView(b)
        return b
    }

    /**
     * Baris aksi form: tombol Batal di kiri dan Simpan di kanan, sejajar
     * satu baris dengan lebar seimbang. Simpan menonjol sebagai aksi utama
     * (gradien), Batal tenang (permukaan + garis tepi).
     *
     * @param layout wadah vertikal tempat baris ditambahkan.
     * @param onCancel aksi tombol Batal.
     * @param onSave aksi tombol Simpan.
     * @return tombol Simpan, mis. untuk dipicu tombol Done keyboard.
     */
    private fun formActionRow(
        layout: LinearLayout,
        onCancel: () -> Unit,
        onSave: () -> Unit
    ): Button {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6); bottomMargin = dp(6) }
        }
        row.addView(Button(this).apply {
            text = "Batal"
            textSize = 16f
            minHeight = dp(58)
            isAllCaps = false
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.accentText)
            background = rounded(palette.surface, 30, palette.border)
            elevation = dp(2).toFloat()
            stateListAnimator = null
            foreground = rippleForeground(30)
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            ).apply { rightMargin = dp(6) }
            setOnClickListener { onCancel() }
        })
        val saveButton = Button(this).apply {
            text = "Simpan  →"
            textSize = 16f
            minHeight = dp(58)
            isAllCaps = false
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            background = gradient(30)
            elevation = dp(6).toFloat()
            stateListAnimator = null
            foreground = rippleForeground(30, Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            ).apply { leftMargin = dp(6) }
            setOnClickListener { onSave() }
        }
        row.addView(saveButton)
        layout.addView(row)
        return saveButton
    }

    /** Compact pill action with icon + label (copy/edit/delete etc.). */
    private fun pill(
        parent: LinearLayout,
        text: String,
        icon: String,
        danger: Boolean = false,
        weight: Float = 0f,
        action: () -> Unit
    ): View {
        val color = if (danger) palette.danger else palette.accentText
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = rounded(if (danger) palette.dangerSurface else palette.surfaceAlt, 20)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            minimumHeight = dp(48)
            isClickable = true; isFocusable = true
            foreground = rippleForeground(20, color)
            contentDescription = text
            layoutParams = if (weight > 0f) {
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight)
                    .apply { rightMargin = dp(8) }
            } else {
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = dp(8) }
            }
            setOnClickListener { action() }
        }
        row.addView(IconView(this, icon, color).apply {
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply { rightMargin = dp(7) }
        })
        row.addView(TextView(this).apply {
            this.text = text
            textSize = 14f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(color)
        })
        parent.addView(row)
        return row
    }

    private fun linkButton(parent: LinearLayout, text: String, action: () -> Unit) {
        parent.addView(TextView(this).apply {
            this.text = text
            textSize = 15f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.accentText)
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(14), dp(8), dp(14))
            minimumHeight = dp(48)
            isClickable = true; isFocusable = true
            foreground = rippleForeground(16)
            setOnClickListener { action() }
        })
    }

    private fun card(layout: LinearLayout): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(18))
            background = rounded(palette.surface, 26, palette.border)
            elevation = dp(3).toFloat()
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8); bottomMargin = dp(10) }
        }
        layout.addView(card)
        return card
    }

    private fun sectionTitle(layout: LinearLayout, text: String) {
        layout.addView(markHeading(TextView(this).apply {
            this.text = text
            textSize = 18f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.text)
            setPadding(dp(4), dp(22), 0, dp(6))
        }))
    }


    /** Floating bottom navigation: exactly Brankas, Backup, Setting. */
    private fun bottomNav(frame: FrameLayout, active: String) {
        val bar = LinearLayout(this).apply {
            tag = TAG_BOTTOM_NAV
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(palette.surface, 28, palette.border)
            elevation = dp(10).toFloat()
            // Fixed height keeps the bar's proportions stable across devices
            // and font scales; the navigation-bar inset lifts it via margin.
            setPadding(dp(6), dp(6), dp(6), dp(6))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(BOTTOM_NAV_HEIGHT_DP),
                Gravity.BOTTOM
            ).apply {
                leftMargin = dp(16); rightMargin = dp(16)
                bottomMargin = dp(BOTTOM_NAV_MARGIN_DP) + insetBottomPx
            }
        }
        listOf(
            Triple("brankas", "Brankas", "shield"),
            Triple("backup", "Backup", "backup"),
            Triple("setting", "Setting", "gear")
        ).forEach { (tab, label, icon) ->
            val isActive = tab == active
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(4), dp(5), dp(4), dp(5))
                background = if (isActive) gradient(22) else rounded(Color.TRANSPARENT, 22)
                isClickable = true; isFocusable = true
                isSelected = isActive
                foreground = rippleForeground(22, if (isActive) Color.WHITE else palette.accent)
                contentDescription = if (isActive) "$label, tab aktif" else label
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f
                ).apply { leftMargin = dp(2); rightMargin = dp(2) }
                setOnClickListener {
                    if (!isActive) {
                        captureListState()
                        showHome(tab)
                    }
                }
            }
            item.addView(IconView(this, icon, if (isActive) Color.WHITE else palette.muted).apply {
                layoutParams = LinearLayout.LayoutParams(dp(22), dp(22))
            })
            item.addView(TextView(this).apply {
                text = label
                textSize = 12f
                typeface = if (isActive) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                setTextColor(if (isActive) Color.WHITE else palette.muted)
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                includeFontPadding = false
                setPadding(0, dp(3), 0, 0)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
            })
            bar.addView(item)
        }
        frame.addView(bar)
    }

    /**
     * Akar layar ber-navigasi bawah.
     *
     * @param active tab aktif untuk penanda navigasi.
     * @param scrollable diteruskan ke [root]; false untuk tab Brankas.
     * @return pasangan bingkai akar dan kolom konten.
     */
    private fun rootWithNav(active: String, scrollable: Boolean = true): Pair<View, LinearLayout> {
        val (frame, layout) = root(hasBottomNav = true, scrollable = scrollable)
        bottomNav(frame as FrameLayout, active)
        return frame to layout
    }

    /** Minimal rounded icon action with a very short label underneath. */
    private fun iconAction(
        parent: LinearLayout,
        label: String,
        icon: String,
        danger: Boolean = false,
        description: String = label,
        action: () -> Unit
    ) {
        val color = if (danger) palette.danger else palette.accentText
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = rounded(if (danger) palette.dangerSurface else palette.surfaceAlt, 20)
            minimumHeight = dp(58)
            setPadding(dp(4), dp(8), dp(4), dp(7))
            isClickable = true; isFocusable = true
            foreground = rippleForeground(20, color)
            contentDescription = description
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { rightMargin = dp(8) }
            setOnClickListener { action() }
        }
        box.addView(IconView(this, icon, color).apply {
            layoutParams = LinearLayout.LayoutParams(dp(21), dp(21))
        })
        box.addView(TextView(this).apply {
            text = label
            textSize = 11f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(color)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, dp(4), 0, 0)
        })
        parent.addView(box)
    }

    /** Clean white menu row: icon chip, title, optional subtitle, chevron. */
    private fun menuRow(
        parent: LinearLayout,
        icon: String,
        title: String,
        subtitle: String? = null,
        danger: Boolean = false,
        action: () -> Unit
    ) {
        val color = if (danger) palette.danger else palette.accentText
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(palette.surface, 24, palette.border)
            elevation = dp(2).toFloat()
            minimumHeight = dp(68)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            isClickable = true; isFocusable = true
            foreground = rippleForeground(24, color)
            contentDescription = if (subtitle.isNullOrBlank()) title else "$title. $subtitle"
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
            setOnClickListener { action() }
        }
        val iconBox = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(46)).apply { rightMargin = dp(14) }
            background = rounded(if (danger) palette.dangerSurface else palette.surfaceAlt, 16)
        }
        iconBox.addView(IconView(this, icon, color).apply {
            layoutParams = FrameLayout.LayoutParams(dp(23), dp(23), Gravity.CENTER)
        })
        row.addView(iconBox)
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        texts.addView(TextView(this).apply {
            text = title
            textSize = 16f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(if (danger) palette.danger else palette.text)
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        if (subtitle != null) texts.addView(TextView(this).apply {
            text = subtitle
            textSize = 13f; setTextColor(palette.muted)
            setPadding(0, dp(2), 0, 0)
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        row.addView(texts)
        row.addView(TextView(this).apply {
            text = "›"
            textSize = 26f; setTextColor(palette.muted)
        })
        parent.addView(row)
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    /**
     * Pembangun modal bersama untuk seluruh dialog aplikasi (PIN,
     * konfirmasi hapus, pratinjau impor, pembaruan/unduhan, pilihan,
     * info): permukaan lembut membulat mengikuti tema gelap-terang,
     * judul jelas, tombol utama gradien menonjol, tombol batal tenang,
     * latar diredupkan halus, dan animasi masuk ±200 ms membesar dari
     * tengah sambil naik lembut. Ukuran mengikuti skala elemen
     * Kecil/Normal/Besar karena semua ukuran dibangun dari dp/sp.
     * API-nya meniru AlertDialog.Builder seperlunya supaya pemanggil
     * lama tidak berubah.
     */
    private inner class ModalBuilder {
        private var title: String? = null
        private var message: String? = null
        private var positiveText: String? = null
        private var positiveListener: ((AlertDialog, Int) -> Unit)? = null
        private var negativeText: String? = null
        private var negativeListener: ((AlertDialog, Int) -> Unit)? = null
        private var items: Array<String>? = null
        private var itemsListener: ((AlertDialog, Int) -> Unit)? = null
        private var customView: View? = null
        private var cancelable = true
        private var loading = false
        private var positiveDanger = false
        private var dismissOnNegative = true
        private var cancelListener: (() -> Unit)? = null
        private var dialog: AlertDialog? = null
        private var root: LinearLayout? = null

        /** Tombol batal yang sudah dibangun, untuk diubah pemanggil. */
        var negativeButton: Button? = null
            private set

        /**
         * Tetapkan judul modal.
         *
         * @param value teks judul.
         * @return pembangun ini untuk dirangkai.
         */
        fun setTitle(value: String): ModalBuilder = apply { title = value }

        /**
         * Tetapkan pesan modal.
         *
         * @param value teks pesan.
         * @return pembangun ini untuk dirangkai.
         */
        fun setMessage(value: String): ModalBuilder = apply { message = value }

        /**
         * Tetapkan tombol utama yang menonjol.
         *
         * @param text label tombol.
         * @param listener aksi ketukan, boleh null untuk sekadar menutup.
         * @return pembangun ini untuk dirangkai.
         */
        fun setPositiveButton(
            text: String,
            listener: ((AlertDialog, Int) -> Unit)?
        ): ModalBuilder = apply {
            positiveText = text
            positiveListener = listener
        }

        /**
         * Tetapkan tombol batal yang tenang.
         *
         * @param text label tombol.
         * @param listener aksi ketukan, boleh null untuk sekadar menutup.
         * @return pembangun ini untuk dirangkai.
         */
        fun setNegativeButton(
            text: String,
            listener: ((AlertDialog, Int) -> Unit)?
        ): ModalBuilder = apply {
            negativeText = text
            negativeListener = listener
        }

        /**
         * Tetapkan daftar pilihan yang bisa diketuk.
         *
         * @param values label tiap pilihan.
         * @param listener aksi pilihan dengan indeksnya.
         * @return pembangun ini untuk dirangkai.
         */
        fun setItems(
            values: Array<String>,
            listener: ((AlertDialog, Int) -> Unit)?
        ): ModalBuilder = apply {
            items = values
            itemsListener = listener
        }

        /**
         * Sisipkan tampilan khusus, mis. progress unduhan.
         *
         * @param view tampilan yang disisipkan di bawah pesan.
         * @return pembangun ini untuk dirangkai.
         */
        fun setView(view: View): ModalBuilder = apply { customView = view }

        /**
         * Atur apakah modal bisa ditutup dengan tombol kembali/ketuk luar.
         *
         * @param value true bila boleh dibatalkan begitu saja.
         * @return pembangun ini untuk dirangkai.
         */
        fun setCancelable(value: Boolean): ModalBuilder = apply { cancelable = value }

        /**
         * Tampilkan pemintal memuat di samping pesan, untuk modal
         * proses seperti pengecekan PIN.
         *
         * @param value true untuk menampilkan pemintal.
         * @return pembangun ini untuk dirangkai.
         */
        fun setLoading(value: Boolean): ModalBuilder = apply { loading = value }

        /**
         * Warnai tombol utama sebagai tindakan berbahaya, mis. hapus.
         *
         * @return pembangun ini untuk dirangkai.
         */
        fun setPositiveDanger(): ModalBuilder = apply { positiveDanger = true }

        /**
         * Atur apakah ketukan tombol batal menutup modal; unduhan
         * mematikannya supaya modal tetap tampil selama membatalkan.
         *
         * @param value true bila ketukan batal menutup modal.
         * @return pembangun ini untuk dirangkai.
         */
        fun setDismissOnNegative(value: Boolean): ModalBuilder =
            apply { dismissOnNegative = value }

        /**
         * Tetapkan aksi bila modal dibatalkan lewat tombol kembali/
         * ketuk luar, mis. membersihkan data pending impor.
         *
         * @param listener aksi pembatalan.
         * @return pembangun ini untuk dirangkai.
         */
        fun setOnCancel(listener: () -> Unit): ModalBuilder =
            apply { cancelListener = listener }

        /**
         * Bangun modal tanpa menampilkannya.
         *
         * @return dialog siap tampil dengan tampilan modern bersama.
         */
        fun create(): AlertDialog {
            val content = buildContent()
            root = content
            val created = AlertDialog.Builder(
                ContextThemeWrapper(
                    this@MainActivity,
                    if (darkMode) {
                        R.style.Theme_BrankasAkun_Dialog_Dark
                    } else {
                        R.style.Theme_BrankasAkun_Dialog_Light
                    }
                )
            ).setView(content).setCancelable(cancelable).create()
            dialog = created
            activeDialogs += created
            created.setOnDismissListener { activeDialogs -= created }
            created.setOnCancelListener { cancelListener?.invoke() }
            return created
        }

        /**
         * Bangun dan tampilkan modal dengan gaya jendela + animasi masuk.
         *
         * @return dialog yang sedang tampil.
         */
        fun show(): AlertDialog {
            val created = create()
            created.show()
            styleWindow(created)
            return created
        }

        /**
         * Terapkan latar transparan, redup halus, lebar wajar, dan
         * animasi masuk pada jendela modal yang baru tampil. Juga
         * dipakai pemanggil yang membuat dialog lewat [create].
         *
         * @param created dialog yang sudah ditampilkan.
         */
        fun styleWindow(created: AlertDialog) {
            created.window?.apply {
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                // Dialog sama amannya dengan layar utama: tidak bisa
                // ditangkap layar/direkam.
                addFlags(
                    WindowManager.LayoutParams.FLAG_SECURE or
                        WindowManager.LayoutParams.FLAG_DIM_BEHIND
                )
                attributes = attributes.apply { dimAmount = 0.45f }
                val width = (resources.displayMetrics.widthPixels * 0.92f).toInt()
                    .coerceAtMost(dp(440))
                setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT)
            }
            root?.apply {
                if (!animationsEnabled()) {
                    alpha = 1f
                    scaleX = 1f
                    scaleY = 1f
                    translationY = 0f
                    return@apply
                }
                alpha = 0f
                scaleX = 0.94f
                scaleY = 0.94f
                translationY = dp(14).toFloat()
                animate().alpha(1f).scaleX(1f).scaleY(1f).translationY(0f)
                    .setDuration(200)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            }
        }

        /**
         * Susun isi modal: judul, pesan/pemintal, tampilan khusus,
         * pilihan, lalu baris tombol.
         *
         * @return akar tampilan modal.
         */
        private fun buildContent(): LinearLayout {
            val content = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded(palette.surface, 28, palette.border)
                setPadding(dp(24), dp(24), dp(24), dp(20))
                // Ketuk area kosong modal di luar input: keyboard hilang.
                setOnTouchListener { _, event ->
                    if (event.action == MotionEvent.ACTION_DOWN) {
                        dismissKeyboardIfTapOutside(
                            dialog?.currentFocus, event.rawX, event.rawY
                        )
                    }
                    false
                }
            }
            title?.let {
                content.addView(markHeading(TextView(this@MainActivity).apply {
                    text = it
                    textSize = 19f
                    typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                    setTextColor(palette.text)
                }))
            }
            if (loading) {
                val row = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(16), 0, dp(4))
                }
                row.addView(ProgressBar(this@MainActivity).apply {
                    isIndeterminate = true
                    indeterminateTintList = ColorStateList.valueOf(palette.accent)
                    layoutParams = LinearLayout.LayoutParams(dp(28), dp(28))
                })
                row.addView(TextView(this@MainActivity).apply {
                    text = message ?: ""
                    textSize = 15f
                    setTextColor(palette.muted)
                    setPadding(dp(14), 0, 0, 0)
                })
                content.addView(row)
            } else {
                message?.let {
                    content.addView(TextView(this@MainActivity).apply {
                        text = it
                        textSize = 15f
                        setTextColor(palette.muted)
                        setLineSpacing(0f, 1.25f)
                        setPadding(0, dp(10), 0, 0)
                    })
                }
            }
            customView?.let {
                it.layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(16) }
                content.addView(it)
            }
            items?.forEachIndexed { index, label ->
                content.addView(TextView(this@MainActivity).apply {
                    text = label
                    textSize = 16f
                    setTextColor(palette.text)
                    background = rounded(palette.surfaceAlt, 16, palette.border)
                    setPadding(dp(18), dp(16), dp(18), dp(16))
                    minimumHeight = dp(48)
                    isClickable = true
                    isFocusable = true
                    foreground = rippleForeground(16)
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(12) }
                    setOnClickListener {
                        hideKeyboard(this)
                        dialog?.dismiss()
                        dialog?.let { d -> itemsListener?.invoke(d, index) }
                    }
                })
            }
            if (positiveText != null || negativeText != null) {
                val buttons = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.END or Gravity.CENTER_VERTICAL
                    setPadding(0, dp(22), 0, 0)
                }
                negativeText?.let { label ->
                    val button = Button(this@MainActivity).apply {
                        text = label
                        textSize = 15f
                        isAllCaps = false
                        setTextColor(palette.muted)
                        background = rounded(palette.chip, 16)
                        setPadding(dp(20), dp(12), dp(20), dp(12))
                        minHeight = dp(48)
                        stateListAnimator = null
                        foreground = rippleForeground(16)
                        setOnClickListener {
                            hideKeyboard(this)
                            if (dismissOnNegative) dialog?.dismiss()
                            dialog?.let { d ->
                                negativeListener?.invoke(d, AlertDialog.BUTTON_NEGATIVE)
                            }
                        }
                    }
                    negativeButton = button
                    buttons.addView(button)
                }
                positiveText?.let { label ->
                    buttons.addView(Button(this@MainActivity).apply {
                        text = label
                        textSize = 15f
                        isAllCaps = false
                        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                        setTextColor(
                            if (positiveDanger && darkMode) palette.dangerSurface
                            else Color.WHITE
                        )
                        background = if (positiveDanger) {
                            rounded(palette.danger, 16)
                        } else {
                            gradient(16)
                        }
                        setPadding(dp(22), dp(12), dp(22), dp(12))
                        minHeight = dp(48)
                        stateListAnimator = null
                        foreground = rippleForeground(16, Color.WHITE)
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { leftMargin = dp(12) }
                        setOnClickListener {
                            hideKeyboard(this)
                            dialog?.dismiss()
                            dialog?.let { d ->
                                positiveListener?.invoke(d, AlertDialog.BUTTON_POSITIVE)
                            }
                        }
                    })
                }
                content.addView(buttons)
            }
            return content
        }
    }

    /**
     * Mulai membangun modal modern bersama; semua dialog aplikasi
     * lewat sini supaya tampilannya konsisten.
     *
     * @return pembangun modal baru.
     */
    private fun dialogBuilder(): ModalBuilder = ModalBuilder()

    private fun infoDialog(title: String, message: String) {
        dialogBuilder().setTitle(title).setMessage(message)
            .setPositiveButton("Mengerti", null).show()
    }

    /**
     * Jalankan pekerjaan latar dengan modal proses yang baru tampil
     * bila pekerjaan melewati ±250 ms. Hasil hanya
     * diterapkan bila token sesi masih sama seperti saat dimulai;
     * bila brankas sempat dikunci di tengah jalan, hasil dibuang dan
     * dibersihkan, tidak membuka/mengubah apa pun.
     *
     * @param message teks modal proses.
     * @param task pekerjaan latar.
     * @param success penerapan hasil di thread utama.
     * @param failure penanganan kegagalan di thread utama.
     * @param executor executor tempat pekerjaan berjalan.
     */
    private fun <T> runBusy(
        message: String,
        task: () -> T,
        success: (T) -> Unit,
        failure: (Exception) -> Unit = { toast(it.message ?: "Terjadi kesalahan") },
        executor: Executor = dataExecutor
    ) {
        if (busyInProgress) return
        busyInProgress = true
        val token = session.current()
        val modal = dialogBuilder()
            .setTitle("Brankas Akun")
            .setMessage(message)
            .setLoading(true)
            .setCancelable(false)
        val dialog = modal.create()
        // Modal sibuk ditunda sebentar: pekerjaan yang selesai cepat
        // tidak sempat memunculkan modal yang berkedip.
        var modalShown = false
        val showModal = Runnable {
            if (!isFinishing && !isDestroyed) {
                dialog.show()
                modal.styleWindow(dialog)
                modalShown = true
            }
        }
        handler.postDelayed(showModal, 250)
        executor.execute {
            try {
                val result = task()
                handler.post {
                    handler.removeCallbacks(showModal)
                    if (modalShown) dialog.dismiss()
                    busyInProgress = false
                    if (session.isCurrent(token) && !isFinishing && !isDestroyed) {
                        success(result)
                    } else {
                        wipeBusyResult(result)
                    }
                }
            } catch (e: Exception) {
                handler.post {
                    handler.removeCallbacks(showModal)
                    if (modalShown) dialog.dismiss()
                    busyInProgress = false
                    if (session.isCurrent(token) && !isFinishing && !isDestroyed) {
                        failure(e)
                    }
                }
            }
        }
    }

    /**
     * Bersihkan hasil pekerjaan latar yang dibuang karena sesi berubah,
     * terutama kunci dan akun terbaca yang dibawanya.
     *
     * @param result hasil yang tidak jadi diterapkan.
     */
    private fun wipeBusyResult(result: Any?) {
        when (result) {
            is ByteArray -> result.fill(0)
            is VaultStore.PinResult.Success -> result.vaultKey.fill(0)
            is PendingImport -> wipePendingImportData(result)
            is PendingReset -> wipePendingResetData(result)
            is ExcelImportResult -> wipeAccountSecrets(result.accounts)
            is Pair<*, *> -> (result.first as? ByteArray)?.fill(0)
            else -> Unit
        }
    }

    /**
     * Pastikan sesi belum berubah sebelum pekerjaan latar menulis data;
     * melempar pengecualian yang dibuang runBusy bila sudah berubah.
     *
     * @param token token sesi saat pekerjaan dimulai.
     */
    private fun requireSession(token: Long) {
        if (!session.isCurrent(token)) {
            throw IllegalStateException("Sesi berubah, pekerjaan dibatalkan")
        }
    }

    /** @param list akun yang password/catatan terbacanya dibersihkan. */
    private fun wipeAccountSecrets(list: List<AccountItem>) {
        list.forEach { it.password = ""; it.note = "" }
    }

    /** @param pending data impor pending yang kunci/akunnya dibersihkan. */
    private fun wipePendingImportData(pending: PendingImport) {
        pending.importedKey.fill(0)
        pending.bytes.fill(0)
        wipeAccountSecrets(pending.importedAccounts)
    }

    /** @param pending data reset pending yang kunci/akunnya dibersihkan. */
    private fun wipePendingResetData(pending: PendingReset) {
        pending.resetKey.fill(0)
        wipeAccountSecrets(pending.resetAccounts)
    }

    // ---------- Setup ----------
    private fun showSetup(googleEmail: String = currentGoogleEmail() ?: "") {
        clearSecrets()
        val emailValue = AuthGatePolicy.normalizeEmail(googleEmail)
        if (emailValue == null) {
            showGoogleGate(existingVault = false)
            return
        }
        val (rootView, layout) = root()
        hero(layout, "Buat brankas", emailValue)
        val master = input(layout, "Master password (min. 12 karakter)", password = true)
        masterPasswordHint(layout)
        val master2 = input(layout, "Ulangi master password", password = true)
        val pin = input(layout, "PIN 6 digit", pin = true)
        val pin2 = input(layout, "Ulangi PIN", pin = true)
        layout.addView(footerNote("PIN hanya untuk HP ini."))

        val lanjutButton = button(layout, "Lanjut") {
            val masterValue = master.text.toString()
            val pinValue = pin.text.toString()
            when {
                !isStrongMaster(masterValue) ->
                    invalidField(master, "Master password min. 12 karakter, 3 jenis karakter.")
                masterValue != master2.text.toString() ->
                    invalidField(master2, "Master password belum sama.")
                pinValue.length != 6 || !pinValue.all { it.isDigit() } ->
                    invalidField(pin, "PIN harus tepat 6 digit angka.")
                pinValue != pin2.text.toString() ->
                    invalidField(pin2, "PIN belum sama.")
                isWeakPin(pinValue) ->
                    invalidField(pin, "PIN terlalu mudah ditebak. Pilih PIN lain.")
                else -> {
                    recoveryKeyChecked = false
                    pendingSetup = PendingSetup(
                        emailValue, masterValue.toCharArray(), pinValue.toCharArray(),
                        VaultCrypto.randomBytes(32), VaultCrypto.randomBytes(32)
                    )
                    showRecoveryKeySetup()
                }
            }
        }
        chainIme(listOf(master, master2, pin, pin2)) { lanjutButton.performClick() }
        divider(layout, "atau")
        button(layout, "Pulihkan backup", primary = false) { startImport() }
        linkButton(layout, "Keluar dari akun Google") { confirmSignOutGoogle() }
        setScreen(rootView) { showSetup(emailValue) }
    }

    private fun isStrongMaster(value: String): Boolean {
        if (value.length < 12) return false
        var kinds = 0
        if (value.any { it.isLowerCase() }) kinds++
        if (value.any { it.isUpperCase() }) kinds++
        if (value.any { it.isDigit() }) kinds++
        if (value.any { !it.isLetterOrDigit() }) kinds++
        return kinds >= 3
    }

    private fun showRecoveryKeySetup() {
        val pending = pendingSetup ?: return routeAfterGoogleSession()
        val recoveryText = VaultCrypto.formatRecoveryKey(pending.recoveryKey)
        val (rootView, layout) = root()
        title(layout, "Recovery key", "Ditampilkan sekali. Simpan terpisah dari HP.")
        val c = card(layout)
        c.addView(TextView(this).apply {
            text = recoveryText
            textSize = 19f
            typeface = Typeface.MONOSPACE
            setTextColor(palette.text)
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(12))
        })
        button(c, "Salin recovery key", primary = false) { copyToClipboard("Recovery key", recoveryText) }
        val check = CheckBox(this).apply {
            text = "Sudah kusimpan di tempat aman"
            textSize = 15f
            setTextColor(palette.text)
            buttonTintList = android.content.res.ColorStateList.valueOf(palette.accent)
            setPadding(0, dp(14), 0, dp(8))
            minHeight = dp(48)
            isChecked = recoveryKeyChecked
            setOnCheckedChangeListener { _, checked -> recoveryKeyChecked = checked }
        }
        layout.addView(check)
        layout.addView(chip("Master + recovery key hilang = data tidak pulih."))
        button(layout, "Selesai") {
            if (!check.isChecked) {
                toast("Centang dulu setelah recovery key disimpan.")
                return@button
            }
            // Salinan untuk thread latar: penguncian yang membersihkan
            // pendingSetup tidak memutasi yang sedang dibaca/ditulis.
            val token = session.current()
            val masterCopy = pending.masterPassword.copyOf()
            val pinCopy = pending.pin.copyOf()
            val vaultKeyCopy = pending.vaultKey.copyOf()
            val recoveryCopy = pending.recoveryKey.copyOf()
            runBusy("Membuat brankas…", {
                try {
                    val salt = VaultCrypto.randomBytes(32)
                    val kek = VaultCrypto.deriveKey(masterCopy, salt, VaultCrypto.MASTER_ITERATIONS)
                    val now = System.currentTimeMillis()
                    val newVault = VaultFile(
                        email = pending.email, createdAt = now, updatedAt = now,
                        iterations = VaultCrypto.MASTER_ITERATIONS, masterSalt = salt,
                        masterWrapped = VaultCrypto.wrapKey(kek, vaultKeyCopy, MASTER_AAD),
                        recoveryWrapped = VaultCrypto.wrapKey(recoveryCopy, vaultKeyCopy, RECOVERY_AAD),
                        vaultIv = ByteArray(12), vaultCiphertext = ByteArray(0)
                    )
                    kek.fill(0)
                    store.encryptAccounts(newVault, vaultKeyCopy, emptyList())
                    requireSession(token)
                    store.writeVault(newVault)
                    val pinOk = runCatching { store.savePin(pinCopy, vaultKeyCopy) }
                        .onFailure { store.disablePin() }.isSuccess
                    Triple(newVault, vaultKeyCopy.copyOf(), pinOk)
                } finally {
                    masterCopy.fill('\u0000'); pinCopy.fill('\u0000')
                    vaultKeyCopy.fill(0); recoveryCopy.fill(0)
                }
            }, { (newVault, key, pinOk) ->
                vault = newVault
                vaultKey = key
                accounts = mutableListOf()
                wipePendingSetup()
                BackupJobService.schedule(this)
                requestNotificationPermission()
                toast(
                    if (pinOk) "Brankas berhasil dibuat."
                    else "Brankas dibuat, PIN dinonaktifkan. Buat PIN baru di Setting."
                )
                showHome()
            })
        }
        linkButton(layout, "Kembali") { wipePendingSetup(); routeAfterGoogleSession() }
        setScreen(rootView) { showRecoveryKeySetup() }
    }

    // ---------- Unlock ----------
    private fun showUnlock(message: String? = null) {
        val currentVault = vault ?: runCatching { store.readVault() }.getOrNull()
        if (currentVault == null) return routeAfterGoogleSession()
        vault = currentVault
        if (!AuthGatePolicy.canProceedToVaultUnlock(currentGoogleEmail(), currentVault.email)) {
            showGoogleGate(existingVault = true)
            return
        }
        val (rootView, layout) = root()
        hero(layout, "Selamat datang", currentVault.email)
        if (message != null) layout.addView(chip(message))

        if (store.hasPin()) {
            val pin = input(layout, "PIN 6 digit", pin = true)
            val lockoutLabel = TextView(this).apply {
                textSize = 14f; typeface = Typeface.DEFAULT_BOLD
                setTextColor(palette.danger); gravity = Gravity.CENTER
                background = rounded(palette.dangerSurface, 18)
                setPadding(dp(16), dp(10), dp(16), dp(10))
                visibility = View.GONE
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(12) }
            }
            layout.addView(lockoutLabel)
            lateinit var bukaButton: Button
            var lockoutGeneration = 0
            /**
             * Tampilkan sisa lockout PIN yang berjalan dan nonaktifkan
             * tombol Buka sampai jedanya habis.
             *
             * @param lockedUntil epoch ms berakhirnya lockout.
             */
            fun startLockout(lockedUntil: Long) {
                val generation = ++lockoutGeneration
                setEnabledDimmed(bukaButton, false)
                lockoutLabel.visibility = View.VISIBLE
                lateinit var tick: Runnable
                tick = Runnable {
                    if (generation != lockoutGeneration) return@Runnable
                    if (!lockoutLabel.isAttachedToWindow) return@Runnable
                    val remainingMs = lockedUntil - System.currentTimeMillis()
                    if (remainingMs <= 0) {
                        lockoutLabel.visibility = View.GONE
                        setEnabledDimmed(bukaButton, true)
                        pin.requestFocus()
                    } else {
                        val seconds = (remainingMs + 999) / 1000
                        lockoutLabel.text =
                            "PIN terkunci sementara. Coba lagi dalam $seconds detik."
                        handler.postDelayed(tick, 250)
                    }
                }
                val remainingMs = lockedUntil - System.currentTimeMillis()
                if (remainingMs > 0) {
                    lockoutLabel.text = "PIN terkunci sementara. Coba lagi dalam " +
                        "${(remainingMs + 999) / 1000} detik."
                }
                handler.postDelayed(tick, 250)
            }
            bukaButton = button(layout, "Buka") {
                val pinValue = pin.text.toString()
                if (pinValue.length != 6) {
                    return@button invalidField(pin, "PIN harus 6 digit.")
                }
                runBusy("Memeriksa PIN…", {
                    store.unlockWithPin(pinValue.toCharArray())
                }, { result ->
                    when (result) {
                        is VaultStore.PinResult.Success -> unlockWithKey(result.vaultKey, fromPin = true)
                        is VaultStore.PinResult.Wrong -> {
                            pin.setText("")
                            if (result.disabled) {
                                toast("PIN nonaktif. Gunakan master password.")
                                showUnlock()
                            } else if (result.lockedUntil > System.currentTimeMillis()) {
                                toast("PIN salah.")
                                startLockout(result.lockedUntil)
                            } else {
                                toast("PIN salah.")
                                pin.requestFocus()
                            }
                        }
                        is VaultStore.PinResult.Locked -> {
                            pin.setText("")
                            toast("PIN terkunci sementara.")
                            startLockout(result.lockedUntil)
                        }
                        VaultStore.PinResult.Missing -> showUnlock("Gunakan master password.")
                    }
                })
            }
            chainIme(listOf(pin)) { bukaButton.performClick() }
            val lockedUntil = store.pinLockedUntil()
            if (lockedUntil > System.currentTimeMillis()) startLockout(lockedUntil)
        }
        if (store.hasPin()) divider(layout, "atau")
        val master = input(layout, "Master password", password = true)
        val masterButton = button(layout, "Buka dengan master", primary = !store.hasPin()) {
            val value = master.text.toString()
            if (value.isEmpty()) {
                return@button invalidField(master, "Isi master password dulu.")
            }
            val token = session.current()
            val vaultSnapshot = currentVault.snapshot()
            runBusy("Membuka brankas…", {
                val kek = VaultCrypto.deriveKey(value.toCharArray(), vaultSnapshot.masterSalt, vaultSnapshot.iterations)
                val key = try {
                    VaultCrypto.unwrapKey(kek, vaultSnapshot.masterWrapped, MASTER_AAD)
                } finally { kek.fill(0) }
                // Vault/backup lama dengan iterasi di bawah standar kini
                // dibungkus ulang memakai salt baru + iterasi penuh.
                if (vaultSnapshot.iterations < VaultCrypto.MASTER_ITERATIONS) {
                    val salt = VaultCrypto.randomBytes(32)
                    val newKek = VaultCrypto.deriveKey(
                        value.toCharArray(), salt, VaultCrypto.MASTER_ITERATIONS
                    )
                    try {
                        vaultSnapshot.masterSalt = salt
                        vaultSnapshot.iterations = VaultCrypto.MASTER_ITERATIONS
                        vaultSnapshot.masterWrapped = VaultCrypto.wrapKey(newKek, key, MASTER_AAD)
                        requireSession(token)
                        store.writeVault(vaultSnapshot)
                    } finally { newKek.fill(0) }
                }
                key to vaultSnapshot
            }, { (key, openedVault) ->
                vault = openedVault
                unlockWithKey(key)
            }, {
                toast("Master password salah atau data rusak.")
                master.requestFocus()
                master.setSelection(master.text.length)
            })
        }
        chainIme(listOf(master)) { masterButton.performClick() }

        linkButton(layout, "Lupa PIN/master?") { showForgot() }
        val links = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        layout.addView(links)
        pill(links, "Pulihkan backup", "import") { startImport() }
        pill(links, "Keluar Google", "user") { confirmSignOutGoogle() }
        setScreen(rootView) { showUnlock(message) }
    }

    /**
     * Dekripsi akun dengan kunci hasil PIN/master lalu masuk beranda.
     * Bila kunci dari PIN ternyata tidak bisa mendekripsi vault, PIN
     * dinonaktifkan otomatis supaya pengguna tidak berputar di error
     * yang sama dan diarahkan ke master password.
     *
     * @param key kunci vault hasil pembukaan.
     * @param fromPin true bila kunci berasal dari PIN lokal.
     */
    private fun unlockWithKey(key: ByteArray, fromPin: Boolean = false) {
        val currentVault = (vault ?: return).snapshot()
        runBusy("Mendekripsi data…", {
            try {
                store.decryptAccounts(currentVault, key)
            } catch (e: Exception) {
                if (fromPin) store.disablePin()
                throw e
            }
        }, { decrypted ->
            vault = currentVault
            vaultKey = key
            accounts = decrypted
            lastInteractionAt = System.currentTimeMillis()
            BackupJobService.schedule(this)
            showHome()
            maybeAutoCheckUpdate()
            offerPendingDownloadedUpdate()
        }, {
            key.fill(0)
            toast(
                if (fromPin) {
                    "PIN tidak cocok dengan brankas ini dan dinonaktifkan. Gunakan master password."
                } else {
                    "Brankas tidak dapat dibuka."
                }
            )
            if (fromPin) showUnlock()
        })
    }

    private fun showForgot() {
        val (rootView, layout) = root()
        title(layout, "Pemulihan", "Masukkan recovery key.")
        val recovery = input(layout, "XXXX-XXXX-XXXX-…", multiline = true, icon = "key", sensitive = true)
        button(layout, "Verifikasi") {
            runBusy("Memverifikasi recovery key…", {
                val currentVault = (vault ?: store.readVault()).snapshot()
                val recoveryBytes = VaultCrypto.parseRecoveryKey(recovery.text.toString())
                val key = VaultCrypto.unwrapKey(recoveryBytes, currentVault.recoveryWrapped, RECOVERY_AAD)
                recoveryBytes.fill(0)
                val decrypted = store.decryptAccounts(currentVault, key)
                PendingReset(currentVault, key, decrypted)
            }, { reset ->
                pendingReset = reset
                showResetCredentials()
            }, { toast("Recovery key salah atau formatnya tidak benar.") })
        }
        linkButton(layout, "Reset lewat email?") {
            infoDialog("Belum aktif", "Reset email belum aktif. Gunakan recovery key.")
        }
        linkButton(layout, "Kembali") { showUnlock() }
        setScreen(rootView, back = { showUnlock(); true }) { showForgot() }
    }

    private fun showResetCredentials() {
        val reset = pendingReset ?: return showUnlock()
        val (rootView, layout) = root()
        title(layout, "Kunci baru", "Buat master password dan PIN baru.")
        val master = input(layout, "Master password baru (min. 12)", password = true)
        masterPasswordHint(layout)
        val master2 = input(layout, "Ulangi master password", password = true)
        val pin = input(layout, "PIN baru 6 digit", pin = true)
        val pin2 = input(layout, "Ulangi PIN", pin = true)
        val simpanButton = button(layout, "Simpan & buka") {
            val masterValue = master.text.toString(); val pinValue = pin.text.toString()
            when {
                !isStrongMaster(masterValue) ->
                    invalidField(master, "Master password belum cukup kuat.")
                masterValue != master2.text.toString() ->
                    invalidField(master2, "Master password belum sama.")
                pinValue.length != 6 || !pinValue.all { it.isDigit() } ->
                    invalidField(pin, "PIN harus tepat 6 digit angka.")
                pinValue != pin2.text.toString() ->
                    invalidField(pin2, "PIN belum sama.")
                isWeakPin(pinValue) ->
                    invalidField(pin, "PIN terlalu mudah ditebak. Pilih PIN lain.")
                else -> {
                    val token = session.current()
                    val vaultSnapshot = reset.resetVault.snapshot()
                    val keyCopy = reset.resetKey.copyOf()
                    val accountsSnapshot = reset.resetAccounts.map { it.copy() }
                    runBusy("Memperbarui kunci…", {
                        val salt = VaultCrypto.randomBytes(32)
                        val kek = VaultCrypto.deriveKey(masterValue.toCharArray(), salt, VaultCrypto.MASTER_ITERATIONS)
                        vaultSnapshot.masterSalt = salt
                        vaultSnapshot.iterations = VaultCrypto.MASTER_ITERATIONS
                        vaultSnapshot.masterWrapped = VaultCrypto.wrapKey(kek, keyCopy, MASTER_AAD)
                        kek.fill(0)
                        store.encryptAccounts(vaultSnapshot, keyCopy, accountsSnapshot)
                        requireSession(token)
                        store.writeVault(vaultSnapshot)
                        val pinOk = runCatching {
                            store.savePin(pinValue.toCharArray(), keyCopy)
                        }.onFailure { store.disablePin() }.isSuccess
                        Triple(vaultSnapshot, keyCopy, pinOk) to accountsSnapshot
                    }, { (done, doneAccounts) ->
                        vault = done.first
                        vaultKey = done.second
                        accounts = doneAccounts.toMutableList()
                        wipePendingReset()
                        toast(
                            if (done.third) "Kunci baru tersimpan."
                            else "Kunci baru tersimpan, PIN dinonaktifkan. Buat PIN baru di Setting."
                        )
                        showHome()
                    })
                }
            }
        }
        chainIme(listOf(master, master2, pin, pin2)) { simpanButton.performClick() }
        setScreen(rootView) { showResetCredentials() }
    }

    private fun showGoogleInfo() {
        val driveStatus = if (DriveBackup.isEnabled(this)) {
            "Backup Google Drive aktif: satu berkas terenkripsi terakhir " +
                "disimpan otomatis. ${DriveBackup.statusText(this)}"
        } else {
            "Backup Google Drive belum diaktifkan; aktifkan di tab Backup."
        }
        infoDialog(
            "Status Google",
            "Login Google aktif: ${currentGoogleEmail() ?: "-"}. " +
                "PIN/master password tetap diperlukan. $driveStatus " +
                "Reset lewat email belum aktif; gunakan recovery key."
        )
    }

    // ---------- Home / CRUD ----------
    private fun showHome(tab: String = currentTab) {
        if (vaultKey == null) return showUnlock()
        // "keamanan" was the pre-1.2.1 id of the Setting tab.
        currentTab = if (tab == "keamanan") "setting" else tab
        // Tab Brankas tidak di-scroll luar: daftar akunnya RecyclerView
        // yang mendaur ulang baris, jadi kolomnya harus setinggi layar.
        val (rootView, layout) = rootWithNav(currentTab, scrollable = currentTab != "brankas")
        header(layout)
        when (currentTab) {
            "backup" -> showBackupTab(layout)
            "setting" -> showSettingTab(layout)
            else -> showVaultTab(layout)
        }
        setScreen(
            rootView,
            back = {
                if (currentTab != "brankas") {
                    showHome("brankas")
                    true
                } else {
                    false
                }
            }
        ) { showHome(currentTab) }
    }

    private fun tabTitle(layout: LinearLayout, text: String, subtitle: String) {
        layout.addView(markHeading(TextView(this).apply {
            this.text = text
            textSize = 32f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.text)
            setPadding(0, dp(24), 0, dp(2))
        }))
        layout.addView(body(subtitle))
    }

    /**
     * Teks keadaan kosong daftar akun dua baris berpetunjuk: baris
     * pertama judulnya, baris kedua langkah berikutnya yang bisa
     * dilakukan pengguna (lebih kecil dan lebih redup).
     *
     * @return teks siap tampil di label kosong.
     */
    private fun emptyStateText(): CharSequence {
        val (title, hint) = if (accounts.isEmpty()) {
            "Belum ada akun" to "Ketuk Tambah untuk menyimpan akun pertama."
        } else {
            "Tidak ditemukan" to "Coba kata kunci lain atau hapus pencarian."
        }
        val text = android.text.SpannableString("$title\n$hint")
        text.setSpan(
            android.text.style.RelativeSizeSpan(0.82f),
            title.length + 1, text.length,
            android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        text.setSpan(
            android.text.style.ForegroundColorSpan(palette.muted),
            title.length + 1, text.length,
            android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        return text
    }

    /**
     * Tab Brankas: judul, pencarian, tombol tambah, dan daftar akun
     * RecyclerView yang mendaur ulang baris — hanya baris terlihat yang
     * dibuat/di-bind, jadi 10.000+ akun tetap ringan. Pencarian berjalan
     * di thread latar dengan debounce; hasil basi dibuang.
     *
     * @param layout kolom konten akar layar (tidak di-scroll luar).
     */
    private fun showVaultTab(layout: LinearLayout) {
        // Baris judul: teks "Brankas" kiri, tombol tambah akun kanan
        // sejajar judul, di atas kolom pencarian.
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(24), 0, dp(2))
        }
        titleRow.addView(markHeading(TextView(this).apply {
            text = "Brankas"
            textSize = 32f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.text)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }))
        titleRow.addView(Button(this).apply {
            text = "＋  Tambah"
            textSize = 15f
            isAllCaps = false
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            background = gradient(24)
            elevation = dp(6).toFloat()
            stateListAnimator = null
            foreground = rippleForeground(24, Color.WHITE)
            contentDescription = "Tambah akun"
            setPadding(dp(20), 0, dp(20), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)
            ).apply { leftMargin = dp(12) }
            setOnClickListener { showAccountForm(null) }
        })
        layout.addView(titleRow)
        // Hitungan awal dari indeks yang sudah ada (bila ada) supaya
        // label hitungan/keadaan kosong langsung benar tanpa kedip
        // menunggu pencarian latar selesai.
        val initialCount = if (searchQuery.isBlank()) {
            accounts.size
        } else {
            searchIndex?.search(searchQuery)?.size
        }
        val countLabel = body(
            if (searchQuery.isBlank() || initialCount == null) {
                "${accounts.size} akun tersimpan"
            } else {
                "$initialCount dari ${accounts.size} akun"
            }
        )
        layout.addView(countLabel)
        val search = input(layout, "Cari akun", searchQuery, icon = "search", clearable = true)
        search.imeOptions = EditorInfo.IME_ACTION_SEARCH
        search.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH ||
                actionId == EditorInfo.IME_ACTION_DONE ||
                actionId == EditorInfo.IME_ACTION_GO
            ) {
                search.clearFocus()
                hideKeyboard(search)
                true
            } else {
                false
            }
        }
        val emptyLabel = TextView(this).apply {
            textSize = 17f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.text); gravity = Gravity.CENTER
            setPadding(dp(16), dp(28), dp(16), dp(28))
            ViewCompat.setAccessibilityLiveRegion(
                this, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE
            )
            val initiallyEmpty = accounts.isEmpty() || initialCount == 0
            text = emptyStateText()
            visibility = if (initiallyEmpty) View.VISIBLE else View.GONE
        }
        layout.addView(emptyLabel)
        val adapter = AccountAdapter()
        val recycler = RecyclerView(this).apply {
            tag = TAG_ACCOUNT_LIST
            layoutManager = LinearLayoutManager(this@MainActivity)
            this.adapter = adapter
            overScrollMode = View.OVER_SCROLL_NEVER
            itemAnimator = null
            visibility = if (accounts.isEmpty() || initialCount == 0) {
                View.GONE
            } else {
                View.VISIBLE
            }
            setHasFixedSize(false)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        layout.addView(recycler)

        /**
         * Jalankan pencarian [searchQuery] di thread latar lalu tampilkan
         * hasilnya bila masih generasi terbaru.
         *
         * @param debounce true menunggu jeda ketik 150 ms dulu.
         */
        fun submitSearch(debounce: Boolean) {
            searchDebounce?.let { handler.removeCallbacks(it) }
            val generation = ++searchGeneration
            val token = session.current()
            val task = Runnable {
                // Snapshot sesudah debounce, bukan per ketikan: menyalin
                // daftar akun hanya sekali saat pencarian benar-benar jalan.
                val query = searchQuery
                val snapshot = accounts.map { it.copy() }
                val oldItems = ArrayList(adapter.items)
                searchExecutor.execute {
                    val index = searchIndex ?: AccountSearchIndex(snapshot).also { searchIndex = it }
                    val results = ArrayList(index.search(query))
                    val diff = DiffUtil.calculateDiff(AccountDiff(oldItems, results))
                    handler.post {
                        if (generation != searchGeneration || !session.isCurrent(token)) return@post
                        adapter.applyResults(results, diff)
                        countLabel.text = if (query.isBlank()) {
                            "${accounts.size} akun tersimpan"
                        } else {
                            "${results.size} dari ${accounts.size} akun"
                        }
                        emptyLabel.text = emptyStateText()
                        emptyLabel.visibility = if (results.isEmpty()) View.VISIBLE else View.GONE
                        recycler.visibility = if (results.isEmpty()) View.GONE else View.VISIBLE
                        pendingListState?.let { state ->
                            (recycler.layoutManager as? LinearLayoutManager)?.onRestoreInstanceState(state)
                            pendingListState = null
                        }
                    }
                }
            }
            if (debounce) {
                searchDebounce = task
                handler.postDelayed(task, 150)
            } else {
                task.run()
            }
        }

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val value = s?.toString() ?: ""
                if (value == searchQuery) return
                searchQuery = value
                submitSearch(debounce = true)
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        submitSearch(debounce = false)
    }

    /**
     * Pembanding DiffUtil daftar akun: identitas dari id, isi dari field
     * yang tampil, supaya pembaruan daftar hanya menyentuh baris berubah.
     *
     * @param old daftar yang sedang tampil.
     * @param new daftar hasil pencarian terbaru.
     */
    private class AccountDiff(
        private val old: List<AccountItem>,
        private val new: List<AccountItem>
    ) : DiffUtil.Callback() {
        /** @return jumlah baris lama. */
        override fun getOldListSize(): Int = old.size

        /** @return jumlah baris baru. */
        override fun getNewListSize(): Int = new.size

        /**
         * @param oldPos posisi di daftar lama.
         * @param newPos posisi di daftar baru.
         * @return true bila akun yang sama.
         */
        override fun areItemsTheSame(oldPos: Int, newPos: Int): Boolean =
            old[oldPos].id == new[newPos].id

        /**
         * @param oldPos posisi di daftar lama.
         * @param newPos posisi di daftar baru.
         * @return true bila isi tampilnya sama persis.
         */
        override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean {
            val a = old[oldPos]; val b = new[newPos]
            return a.service == b.service && a.username == b.username && a.password == b.password &&
                a.category == b.category && a.url == b.url && a.note == b.note
        }
    }

    /**
     * Adapter daftar akun dengan daur ulang baris. Hierarki view kartu
     * dibangun sekali per ViewHolder; bind hanya mengisi teks/visibilitas,
     * tanpa membuat drawable/ikon baru per baris per gulir.
     */
    private inner class AccountAdapter : RecyclerView.Adapter<AccountAdapter.Holder>() {

        /** Daftar yang sedang tampil. */
        var items: List<AccountItem> = emptyList()
            private set

        /**
         * Terapkan hasil pencarian + diff yang sudah dihitung di latar.
         *
         * @param results daftar baru.
         * @param diff hasil DiffUtil dari daftar lama ke [results].
         */
        fun applyResults(results: List<AccountItem>, diff: DiffUtil.DiffResult) {
            items = results
            diff.dispatchUpdatesTo(this)
        }

        /** @return jumlah baris tampil. */
        override fun getItemCount(): Int = items.size

        /**
         * Buat ViewHolder kartu akun baru (hanya sebanyak baris terlihat
         * ditambah cadangan daur ulang RecyclerView).
         *
         * @param parent RecyclerView induk.
         * @param viewType tidak dipakai, satu jenis baris.
         * @return holder siap bind.
         */
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder = Holder(buildCard())

        /**
         * Isi holder posisi [position] dengan data akunnya.
         *
         * @param holder holder yang didaur ulang.
         * @param position posisi akun di [items].
         */
        override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(items[position])

        /**
         * Bangun hierarki view satu kartu akun, sekali per holder.
         *
         * @return akar kartu.
         */
        private fun buildCard(): View {
            val c = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(18), dp(20), dp(18))
                background = rounded(palette.surface, 26, palette.border)
                elevation = dp(3).toFloat()
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8); bottomMargin = dp(10) }
            }
            val topRow = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            }
            topRow.addView(TextView(this@MainActivity).apply {
                tag = TAG_AVATAR
                textSize = 20f; typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE); gravity = Gravity.CENTER
                background = gradient(18)
                layoutParams = LinearLayout.LayoutParams(dp(52), dp(52)).apply { rightMargin = dp(14) }
            })
            val names = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            names.addView(TextView(this@MainActivity).apply {
                tag = TAG_SERVICE
                textSize = 19f; typeface = Typeface.DEFAULT_BOLD
                setTextColor(palette.text)
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            names.addView(TextView(this@MainActivity).apply {
                tag = TAG_USERNAME
                textSize = 14f; setTextColor(palette.muted)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            topRow.addView(names)
            topRow.addView(TextView(this@MainActivity).apply {
                tag = TAG_CATEGORY
                textSize = 12f; typeface = Typeface.DEFAULT_BOLD
                setTextColor(palette.accentText)
                background = rounded(palette.chip, 14)
                setPadding(dp(10), dp(5), dp(10), dp(5))
                maxLines = 1
                maxWidth = dp(120)
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            c.addView(topRow)
            c.addView(body("").apply { tag = TAG_URL })
            c.addView(body("").apply { tag = TAG_NOTE })

            val passRow = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                background = rounded(palette.surfaceAlt, 18)
                setPadding(dp(16), dp(4), dp(6), dp(4))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(12); bottomMargin = dp(12) }
                minimumHeight = dp(52)
            }
            passRow.addView(TextView(this@MainActivity).apply {
                tag = TAG_PASSWORD
                text = "••••••••"
                textSize = 16f; setTextColor(palette.text)
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            val eyeBox = FrameLayout(this@MainActivity).apply {
                tag = TAG_EYE_BOX
                layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
                isClickable = true; isFocusable = true
                foreground = rippleForeground(24)
            }
            eyeBox.addView(IconView(this@MainActivity, "eye", palette.muted).apply {
                tag = TAG_EYE_ON
                layoutParams = FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER)
                visibility = View.GONE
            })
            eyeBox.addView(IconView(this@MainActivity, "eyeOff", palette.muted).apply {
                tag = TAG_EYE_OFF
                layoutParams = FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER)
            })
            passRow.addView(eyeBox)
            c.addView(passRow)

            val actions = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL }
            iconAction(actions, "Username", "user", description = "Salin username") {}
            actions.getChildAt(actions.childCount - 1).tag = TAG_COPY_USER
            iconAction(actions, "Password", "key", description = "Salin password") {}
            actions.getChildAt(actions.childCount - 1).tag = TAG_COPY_PASS
            iconAction(actions, "Edit", "edit") {}
            actions.getChildAt(actions.childCount - 1).tag = TAG_EDIT
            iconAction(actions, "Hapus", "trash", danger = true) {}
            actions.getChildAt(actions.childCount - 1).tag = TAG_DELETE
            c.addView(actions)
            return c
        }

        /** Satu kartu akun yang didaur ulang antar-akun saat digulir. */
        inner class Holder(card: View) : RecyclerView.ViewHolder(card) {
            /** Akun yang sedang ditampilkan holder ini. */
            var account: AccountItem? = null
            private var passwordVisible = false

            private val avatar: TextView = itemView.findViewWithTag(TAG_AVATAR)
            private val serviceText: TextView = itemView.findViewWithTag(TAG_SERVICE)
            private val usernameText: TextView = itemView.findViewWithTag(TAG_USERNAME)
            private val categoryText: TextView = itemView.findViewWithTag(TAG_CATEGORY)
            private val urlText: TextView = itemView.findViewWithTag(TAG_URL)
            private val noteText: TextView = itemView.findViewWithTag(TAG_NOTE)
            private val passwordText: TextView = itemView.findViewWithTag(TAG_PASSWORD)
            private val eyeOn: View = itemView.findViewWithTag(TAG_EYE_ON)
            private val eyeOff: View = itemView.findViewWithTag(TAG_EYE_OFF)

            init {
                itemView.findViewWithTag<View>(TAG_EYE_BOX).setOnClickListener {
                    passwordVisible = !passwordVisible
                    renderPassword()
                }
                itemView.findViewWithTag<View>(TAG_COPY_USER).setOnClickListener {
                    account?.let { copyToClipboard("Username", it.username) }
                }
                itemView.findViewWithTag<View>(TAG_COPY_PASS).setOnClickListener {
                    account?.let { copyToClipboard("Password", it.password) }
                }
                itemView.findViewWithTag<View>(TAG_EDIT).setOnClickListener {
                    account?.let { showAccountForm(it) }
                }
                itemView.findViewWithTag<View>(TAG_DELETE).setOnClickListener {
                    account?.let { confirmDelete(it) }
                }
            }

            /**
             * Tampilkan [item] di kartu ini; password selalu mulai
             * tersembunyi setiap bind supaya daur ulang tidak membocorkan
             * password akun sebelumnya.
             *
             * @param item akun yang ditampilkan.
             */
            fun bind(item: AccountItem) {
                account = item
                passwordVisible = false
                avatar.text = item.service.trim().firstOrNull()?.uppercase() ?: "?"
                serviceText.text = item.service
                usernameText.text = item.username
                categoryText.text = item.category
                categoryText.visibility = if (item.category.isBlank()) View.GONE else View.VISIBLE
                urlText.text = item.url
                urlText.visibility = if (item.url.isBlank()) View.GONE else View.VISIBLE
                noteText.text = item.note
                noteText.visibility = if (item.note.isBlank()) View.GONE else View.VISIBLE
                itemView.findViewWithTag<View>(TAG_EDIT).contentDescription =
                    "Edit akun ${item.service}"
                itemView.findViewWithTag<View>(TAG_DELETE).contentDescription =
                    "Hapus akun ${item.service}"
                renderPassword()
            }

            /** Gambar ulang baris password sesuai keadaan terlihat/tidak. */
            private fun renderPassword() {
                passwordText.text = if (passwordVisible) account?.password ?: "" else "••••••••"
                eyeOn.visibility = if (passwordVisible) View.VISIBLE else View.GONE
                eyeOff.visibility = if (passwordVisible) View.GONE else View.VISIBLE
                itemView.findViewWithTag<View>(TAG_EYE_BOX).contentDescription =
                    if (passwordVisible) {
                        "Sembunyikan password ${account?.service ?: ""}"
                    } else {
                        "Tampilkan password ${account?.service ?: ""}"
                    }
            }


        }
    }

    private fun showBackupTab(layout: LinearLayout) {
        tabTitle(layout, "Backup", "Selalu terenkripsi")
        val status = card(layout)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        val iconBox = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(52), dp(52)).apply { rightMargin = dp(14) }
            background = gradient(18)
        }
        iconBox.addView(IconView(this, "shield", Color.WHITE).apply {
            layoutParams = FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER)
        })
        row.addView(iconBox)
        row.addView(TextView(this).apply {
            text = BackupJobService.statusText(this@MainActivity)
            textSize = 15f; setTextColor(palette.text)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        status.addView(row)
        layout.addView(Space(10))
        if (DriveBackup.isEnabled(this)) {
            menuRow(layout, "globe", "Backup Google Drive", "Aktif • satu berkas terakhir") {
                uploadDriveNow()
            }
            menuRow(layout, "import", "Pulihkan dari Drive", "Backup terakhir di Google Drive") {
                restoreFromDrive()
            }
        } else {
            menuRow(layout, "globe", "Aktifkan backup Drive", "Satu berkas terenkripsi di Google Drive") {
                explainDriveBackup()
            }
        }
        menuRow(layout, "export", "Ekspor file", ".brankasbackup") { startExport() }
        menuRow(layout, "globe", "Bagikan", "Drive / Gmail") { shareBackup() }
        menuRow(layout, "import", "Impor / pulihkan", "Dari file backup") { startImport() }
        menuRow(layout, "import", "Impor akun Excel", "Kolom no, username, password, web/note") { startExcelImport() }
        menuRow(layout, "export", "Template Excel", "File contoh kosong untuk diisi") { startTemplateSave() }
        layout.addView(footerNote("Membuka backup perlu master password atau recovery key. Impor Excel masuk ke brankas yang sedang terbuka."))
    }

    private fun showSettingTab(layout: LinearLayout) {
        tabTitle(layout, "Setting", vault?.email ?: "")
        elementSizeRow(layout)
        if (store.hasPin()) {
            menuRow(layout, "key", "PIN cepat", "Aktif di HP ini") {
                infoDialog("PIN cepat", "PIN aktif. PIN hanya membuka brankas di HP ini; backup tetap perlu master password atau recovery key.")
            }
        } else {
            menuRow(layout, "key", "Buat PIN cepat", "Buka lebih cepat di HP ini") { showCreatePin() }
        }
        menuRow(layout, "info", "Status Google", currentGoogleEmail() ?: "Belum masuk") { showGoogleInfo() }
        menuRow(layout, "shield", "Enkripsi", "AES-256-GCM • kunci otomatis 5 menit") {
            infoDialog(
                "Enkripsi",
                "Brankas terenkripsi AES-256-GCM. Master password diproses PBKDF2-HMAC-SHA256 ${VaultCrypto.MASTER_ITERATIONS} iterasi. PIN dilindungi kunci aman Android."
            )
        }
        menuRow(
            layout, "import", "Pembaruan",
            "Versi ${currentVersionName(this)} (${currentVersionCode(this)})"
        ) { checkUpdate(manual = true) }
        menuRow(layout, "user", "Keluar Google", "Brankas ikut terkunci") { confirmSignOutGoogle() }
        menuRow(layout, "lock", "Kunci sekarang", danger = true) { lockVault("Brankas dikunci.") }
    }

    /**
     * Kartu pengaturan ukuran elemen di tab Setting: tiga pilihan
     * Kecil/Normal/Besar, yang aktif ditandai, dan pilihan langsung
     * berlaku begitu diketuk (layar dirender ulang dengan skala baru).
     *
     * @param layout kolom konten tab Setting.
     */
    private fun elementSizeRow(layout: LinearLayout) {
        val card = card(layout)
        card.addView(TextView(this).apply {
            text = "Ukuran elemen"
            textSize = 16f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.text)
        })
        card.addView(TextView(this).apply {
            text = "Card, tombol, dan form input. Besar adalah ukuran asal."
            textSize = 13f; setTextColor(palette.muted)
            setPadding(0, dp(2), 0, dp(12))
        })
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(palette.surfaceAlt, 20, palette.border)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        ElementSize.entries.forEach { size ->
            val selected = size == elementSize
            row.addView(TextView(this).apply {
                text = size.label
                textSize = 15f; typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setTextColor(if (selected) Color.WHITE else palette.muted)
                background = if (selected) gradient(16) else rounded(Color.TRANSPARENT, 16)
                setPadding(dp(8), dp(12), dp(8), dp(12))
                minimumHeight = dp(48)
                isClickable = true; isFocusable = true
                foreground = rippleForeground(16, if (selected) Color.WHITE else palette.accent)
                isSelected = selected
                contentDescription = "Ukuran elemen ${size.label}" +
                    if (selected) ", aktif" else ""
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                )
                setOnClickListener { setElementSize(size) }
            })
        }
        card.addView(row)
    }

    private fun showCreatePin() {
        val key = vaultKey ?: return showUnlock()
        val (rootView, layout) = root()
        title(layout, "PIN cepat", "Hanya untuk HP ini.")
        val pin = input(layout, "PIN 6 digit", pin = true)
        val pin2 = input(layout, "Ulangi PIN", pin = true)
        val simpanPinButton = button(layout, "Simpan PIN") {
            val value = pin.text.toString()
            if (value.length != 6 || !value.all { it.isDigit() }) {
                return@button invalidField(pin, "PIN harus 6 digit angka.")
            }
            if (value != pin2.text.toString()) {
                return@button invalidField(pin2, "PIN belum sama.")
            }
            if (isWeakPin(value)) {
                return@button invalidField(pin, "PIN terlalu mudah ditebak. Pilih PIN lain.")
            }
            val keyCopy = key.copyOf()
            runBusy("Menyimpan PIN…", {
                try {
                    store.savePin(value.toCharArray(), keyCopy)
                } finally {
                    keyCopy.fill(0)
                }
            }, {
                toast("PIN aktif."); showHome("setting")
            })
        }
        chainIme(listOf(pin, pin2)) { simpanPinButton.performClick() }
        linkButton(layout, "Kembali") { showHome("setting") }
        setScreen(rootView, back = { showHome("setting"); true }) { showCreatePin() }
    }

    private fun showAccountForm(existing: AccountItem?) {
        if (vaultKey == null) return showUnlock()
        // Posisi gulir daftar dipertahankan untuk kembali sesudah
        // simpan/batal; render ulang form (tema/ukuran) tidak menimpanya
        // karena daftar tidak sedang tampil saat itu.
        captureListState()
        val (rootView, layout) = root()
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
        top.addView(themeToggle())
        layout.addView(top)
        layout.addView(Space(8))
        layout.addView(logoSquircle(78))
        layout.addView(markHeading(TextView(this).apply {
            text = if (existing == null) "Tambah akun" else "Edit akun"
            textSize = 30f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.text); gravity = Gravity.CENTER
            setPadding(0, dp(18), 0, dp(18))
        }))
        val errorText = TextView(this).apply {
            textSize = 14f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.danger); gravity = Gravity.CENTER
            background = rounded(palette.dangerSurface, 18)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            visibility = View.GONE
            ViewCompat.setAccessibilityLiveRegion(
                this, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }
        layout.addView(errorText)
        val service = input(layout, "Nama layanan *", existing?.service ?: "", icon = "shield")
        val username = input(layout, "Username / email *", existing?.username ?: "", icon = "user")
        val password = input(layout, "Password *", existing?.password ?: "", password = true)
        val genRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        pill(genRow, "Buat password kuat", "dice") {
            /**
             * Isi field password dengan password kuat baru.
             */
            fun generate() {
                password.setText(VaultCrypto.generatePassword(20))
                toast("Password kuat dibuat.")
            }
            if (password.text.isEmpty()) {
                generate()
            } else {
                dialogBuilder()
                    .setTitle("Ganti password?")
                    .setMessage("Password yang sekarang terisi akan diganti password kuat baru.")
                    .setNegativeButton("Batal", null)
                    .setPositiveButton("Buat baru") { _, _ -> generate() }
                    .show()
            }
        }
        layout.addView(genRow)
        layout.addView(Space(12))
        val url = input(layout, "URL (opsional)", existing?.url ?: "", icon = "globe")
        val category = input(layout, "Kategori (opsional)", existing?.category ?: "", icon = "tag")
        val note = input(layout, "Catatan (opsional)", existing?.note ?: "", multiline = true, icon = "note")

        val fields = listOf(service, username, password, url, category, note)
        val initialValues = listOf(
            existing?.service ?: "", existing?.username ?: "",
            existing?.password ?: "", existing?.url ?: "",
            existing?.category ?: "", existing?.note ?: ""
        )

        /** @return true bila isi form berbeda dari isi awalnya. */
        fun isDirty(): Boolean =
            fields.map { it.text.toString() } != initialValues

        /**
         * Tinggalkan form menuju daftar; bila form kotor, minta
         * konfirmasi membuang perubahan dulu. Dipakai tombol Batal
         * maupun tombol Back.
         */
        fun requestLeaveForm() {
            if (!isDirty()) {
                showHome("brankas")
                return
            }
            dialogBuilder()
                .setTitle("Buang perubahan?")
                .setMessage("Perubahan di form ini belum disimpan dan akan hilang.")
                .setNegativeButton("Tetap di sini", null)
                .setPositiveDanger()
                .setPositiveButton("Buang") { _, _ -> showHome("brankas") }
                .show()
        }

        lateinit var saveButton: Button

        /**
         * Simpan daftar akun baru hasil form; pencarian dibersihkan
         * sesudah berhasil supaya akun yang baru disimpan terlihat.
         *
         * @param newAccounts daftar akun lengkap sesudah perubahan.
         */
        fun proceedSave(newAccounts: List<AccountItem>) {
            setEnabledDimmed(saveButton, false)
            saveAccounts(newAccounts, {
                searchQuery = ""
                toast("Tersimpan.")
                showHome("brankas")
            }, {
                setEnabledDimmed(saveButton, true)
            })
        }

        saveButton = formActionRow(layout, onCancel = { requestLeaveForm() }) {
            val serviceValue = service.text.toString().trim()
            val usernameValue = username.text.toString().trim()
            val passwordValue = password.text.toString()
            if (serviceValue.isEmpty() || usernameValue.isEmpty() || passwordValue.isEmpty()) {
                errorText.text = "Layanan, username, dan password wajib diisi."
                errorText.visibility = View.VISIBLE
                when {
                    serviceValue.isEmpty() -> service.requestFocus()
                    usernameValue.isEmpty() -> username.requestFocus()
                    else -> password.requestFocus()
                }
                return@formActionRow
            }
            errorText.visibility = View.GONE
            val item = AccountItem(
                id = existing?.id ?: java.util.UUID.randomUUID().toString(),
                service = serviceValue,
                url = url.text.toString().trim(),
                username = usernameValue,
                password = passwordValue,
                category = category.text.toString().trim(),
                note = note.text.toString().trim(),
                updatedAt = System.currentTimeMillis()
            )
            val newAccounts = if (existing == null) {
                accounts + item
            } else {
                accounts.map { if (it.id == existing.id) item else it }
            }
            val duplicate = accounts.any {
                it.id != existing?.id &&
                    it.service.trim().equals(serviceValue, ignoreCase = true) &&
                    it.username.trim().equals(usernameValue, ignoreCase = true)
            }
            if (duplicate) {
                dialogBuilder()
                    .setTitle("Akun serupa sudah ada")
                    .setMessage(
                        "Sudah ada akun $serviceValue dengan username " +
                            "$usernameValue. Tetap simpan sebagai akun terpisah?"
                    )
                    .setNegativeButton("Batal", null)
                    .setPositiveButton("Tetap simpan") { _, _ -> proceedSave(newAccounts) }
                    .show()
            } else {
                proceedSave(newAccounts)
            }
        }
        chainIme(fields) { saveButton.performClick() }
        setScreen(rootView, back = { requestLeaveForm(); true }) {
            showAccountForm(existing)
        }
    }

    private fun confirmDelete(account: AccountItem) {
        dialogBuilder()
            .setTitle("Hapus akun?")
            .setMessage(
                "${account.service} (${account.username}) akan dihapus permanen."
            )
            .setNegativeButton("Batal", null)
            .setPositiveDanger()
            .setPositiveButton("Hapus") { _, _ ->
                captureListState()
                saveAccounts(accounts.filterNot { it.id == account.id }, {
                    toast("Akun dihapus.")
                    showHome("brankas")
                })
            }.show()
    }

    /**
     * Simpan daftar akun baru terenkripsi. Daftar di memori hanya
     * diganti sesudah penulisan berhasil; bila gagal, data lama tetap
     * utuh dan indeks pencarian tidak dibuang. Ketukan ganda selama
     * penyimpanan berjalan diabaikan.
     *
     * @param newAccounts daftar akun lengkap yang akan disimpan.
     * @param done dipanggil di thread utama sesudah tersimpan.
     * @param failed dipanggil di thread utama bila penyimpanan gagal.
     */
    private fun saveAccounts(
        newAccounts: List<AccountItem>,
        done: () -> Unit,
        failed: () -> Unit = {}
    ) {
        if (accountSaveInProgress) return
        if (busyInProgress) {
            failed()
            return
        }
        val currentVault = vault ?: return
        val key = vaultKey ?: return
        accountSaveInProgress = true
        // Enkripsi dari salinan akun/vault/kunci: penguncian atau edit
        // berikutnya tidak memutasi objek yang sedang dibaca latar, dan
        // salinan inilah yang menjadi daftar di memori bila berhasil.
        val token = session.current()
        val vaultSnapshot = currentVault.snapshot()
        val keyCopy = key.copyOf()
        val accountsSnapshot = newAccounts.map { it.copy() }.toMutableList()
        runBusy("Menyimpan…", {
            try {
                store.encryptAccounts(vaultSnapshot, keyCopy, accountsSnapshot)
                requireSession(token)
                store.writeVault(vaultSnapshot)
                vaultSnapshot
            } finally {
                keyCopy.fill(0)
            }
        }, { saved ->
            accountSaveInProgress = false
            vault = saved
            accounts = accountsSnapshot
            searchIndex = null
            done()
        }, {
            accountSaveInProgress = false
            toast("Gagal menyimpan: ${it.message}")
            failed()
        })
    }

    /**
     * Salin nilai sensitif ke clipboard, ditandai sensitif di Android 13+
     * supaya pratinjau clipboard tidak menampilkannya, dan dibersihkan
     * sesudah 30 detik bila isinya belum diganti pengguna.
     *
     * @param label label klip untuk toast.
     * @param value nilai yang disalin.
     */
    private fun copyToClipboard(label: String, value: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = ClipData.newPlainText(label, value)
        if (Build.VERSION.SDK_INT >= 33) {
            clip.description.extras = android.os.PersistableBundle().apply {
                putBoolean("android.content.extra.IS_SENSITIVE", true)
            }
        }
        clipboard.setPrimaryClip(clip)
        lastCopiedValue = value
        toast("$label disalin. Dibersihkan dari clipboard dalam 30 detik.")
        handler.postDelayed({
            val current = clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
            if (current == value) {
                if (Build.VERSION.SDK_INT >= 28) clipboard.clearPrimaryClip()
                else clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
            }
        }, 30_000)
    }

    /**
     * Kunci brankas sekarang: token sesi naik, dialog ditutup, rahasia
     * dibuang, lalu kembali ke gerbang PIN/master.
     *
     * @param message pesan di layar tujuan, bila ada.
     */
    private fun lockVault(message: String? = null) {
        session.invalidate()
        clearSecrets()
        searchQuery = ""
        routeAfterGoogleSession(message)
    }

    /**
     * Buang kunci, akun terbaca, dan indeks pencarian dari memori, tutup
     * dialog yang tampil, dan bersihkan clipboard bila isinya salinan
     * aplikasi. Objek akun yang mungkin sedang dibaca thread latar
     * tidak dimutasi; pekerjaan latar memakai salinannya sendiri dan
     * hasilnya dibuang lewat token sesi.
     */
    private fun clearSecrets() {
        session.invalidate()
        activeDialogs.toList().forEach { runCatching { it.dismiss() } }
        clearClipboardIfOurs()
        accountSaveInProgress = false
        searchIndex = null
        searchGeneration++
        vaultKey?.fill(0); vaultKey = null
        accounts = mutableListOf()
        wipePendingSetup()
        wipePendingImport()
        wipePendingReset()
    }

    /** Bersihkan clipboard hanya bila isinya salinan aplikasi ini. */
    private fun clearClipboardIfOurs() {
        val copied = lastCopiedValue ?: return
        lastCopiedValue = null
        runCatching {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val current = clipboard.primaryClip?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)?.coerceToText(this)?.toString()
            if (current == copied) {
                if (Build.VERSION.SDK_INT >= 28) clipboard.clearPrimaryClip()
                else clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
            }
        }
    }

    /** Bersihkan dan buang data setup pending. */
    private fun wipePendingSetup() {
        pendingSetup?.let {
            it.masterPassword.fill('\u0000'); it.pin.fill('\u0000')
            it.vaultKey.fill(0); it.recoveryKey.fill(0)
        }
        pendingSetup = null
    }

    /** Bersihkan dan buang data impor pending. */
    private fun wipePendingImport() {
        pendingImport?.let { wipePendingImportData(it) }
        pendingImport = null
    }

    /** Bersihkan dan buang data reset pending. */
    private fun wipePendingReset() {
        pendingReset?.let { wipePendingResetData(it) }
        pendingReset = null
    }

    // ---------- Backup export/import/share ----------

    /**
     * Jelaskan backup Google Drive sebelum meminta izinnya pertama kali:
     * satu berkas terenkripsi di ruang aplikasi tersembunyi Drive
     * (appDataFolder), ditimpa tiap backup supaya tidak memakan tempat.
     */
    private fun explainDriveBackup() {
        dialogBuilder()
            .setTitle("Backup Google Drive")
            .setMessage(
                "Setiap backup juga disimpan ke Google Drive akun yang sedang login, " +
                    "di ruang khusus aplikasi yang tersembunyi. Hanya satu berkas " +
                    "terenkripsi terakhir yang disimpan, berkas lama ditimpa. " +
                    "Aplikasi tidak bisa melihat berkas Drive lain milik Ayah."
            )
            .setNegativeButton("Batal", null)
            .setPositiveButton("Aktifkan") { _, _ -> requestDriveConsent() }
            .show()
    }

    /**
     * Minta otorisasi Drive; bila Google menampilkan layar persetujuan,
     * jalankan resolusinya dan lanjutkan di onActivityResult.
     */
    private fun requestDriveConsent() {
        suppressAutoLockUntil = System.currentTimeMillis() + 3 * 60 * 1000
        runBusy("Meminta izin Google Drive…", {
            DriveBackup.authorize(this)
        }, { result ->
            val resolution = result.pendingIntent
            if (result.hasResolution() && resolution != null) {
                runCatching {
                    startIntentSenderForResult(
                        resolution.intentSender, REQUEST_DRIVE_CONSENT, null, 0, 0, 0
                    )
                }.onFailure { toast("Layar izin Drive tidak dapat dibuka.") }
            } else {
                DriveBackup.setEnabled(this)
                uploadDriveNow()
            }
        }, { toast("Izin Drive gagal diminta. Coba lagi.") }, networkExecutor)
    }

    /**
     * Unggah backup terenkripsi terbaru ke Drive sekarang juga, lalu
     * segarkan tab Backup supaya statusnya terlihat.
     */
    private fun uploadDriveNow() {
        runBusy("Mengunggah backup ke Google Drive…", {
            DriveBackup.uploadLatest(this, store.readVaultBytes())
        }, {
            toast("Backup tersimpan di Google Drive.")
            showHome("backup")
        }, {
            toast("Backup Drive belum terkirim; statusnya di tab Backup.")
            showHome("backup")
        }, networkExecutor)
    }

    /**
     * Unduh backup terakhir dari Drive lalu masuk alur pulihkan yang ada
     * (verifikasi master password/recovery key sebelum vault diganti).
     */
    private fun restoreFromDrive() {
        suppressAutoLockUntil = System.currentTimeMillis() + 3 * 60 * 1000
        runBusy("Mengunduh backup dari Google Drive…", {
            val bytes = DriveBackup.downloadLatest(this)
            bytes to VaultFile.fromJson(JSONObject(bytes.toString(Charsets.UTF_8)))
        }, { (bytes, imported) -> askImportCredential(bytes, imported) }, {
            if (it is DriveConsentNeededException) {
                toast("Aktifkan backup Drive dulu untuk memberi izin.")
            } else {
                toast("Backup Drive tidak dapat diunduh. Coba lagi.")
            }
        }, networkExecutor)
    }

    private fun startExport() {
        if (!store.exists()) return toast("Brankas belum dibuat.")
        suppressAutoLockUntil = System.currentTimeMillis() + 3 * 60 * 1000
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/octet-stream"
            putExtra(Intent.EXTRA_TITLE, "brankas-akun-backup.brankasbackup")
        }
        startActivityForResult(intent, REQUEST_EXPORT)
    }

    private fun startImport() {
        suppressAutoLockUntil = System.currentTimeMillis() + 3 * 60 * 1000
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        startActivityForResult(intent, REQUEST_IMPORT)
    }

    /**
     * Mulai impor akun dari file Excel .xlsx format baru ke brankas
     * yang sedang terbuka; pemilih file sistem yang dipakai.
     */
    private fun startExcelImport() {
        if (vaultKey == null) return toast("Buka brankas dulu, lalu impor Excel.")
        suppressAutoLockUntil = System.currentTimeMillis() + 3 * 60 * 1000
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf(type, "application/octet-stream", "*/*"))
        }
        startActivityForResult(intent, REQUEST_IMPORT_EXCEL)
    }

    /**
     * Simpan template Excel kosong format baru ke lokasi pilihan
     * pengguna lewat pemilih file sistem.
     */
    private fun startTemplateSave() {
        suppressAutoLockUntil = System.currentTimeMillis() + 3 * 60 * 1000
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            putExtra(Intent.EXTRA_TITLE, "template-akun-brankas.xlsx")
        }
        startActivityForResult(intent, REQUEST_TEMPLATE_EXCEL)
    }

    /**
     * Tampilkan pratinjau hasil baca Excel dan minta konfirmasi
     * sebelum akun benar-benar dimasukkan ke vault.
     *
     * @param result hasil parse Excel beserta hitungan baris dilewati.
     */
    private fun confirmExcelImport(result: ExcelImportResult) {
        if (result.accounts.isEmpty()) {
            infoDialog(
                "Tidak ada akun masuk",
                "Tidak ditemukan baris akun yang valid. ${result.skippedEmpty} baris kosong/rusak dan ${result.skippedDuplicate} duplikat dilewati."
            )
            return
        }
        dialogBuilder()
            .setTitle("Impor akun Excel?")
            .setMessage(
                "${result.accounts.size} akun siap masuk ke brankas ini.\n" +
                    "${result.skippedEmpty} baris kosong/rusak dilewati, " +
                    "${result.skippedDuplicate} duplikat dilewati.\n\n" +
                    "Akun yang sudah ada tidak diubah."
            )
            .setNegativeButton("Batal") { _, _ -> wipeAccountSecrets(result.accounts) }
            .setOnCancel { wipeAccountSecrets(result.accounts) }
            .setPositiveButton("Impor") { _, _ ->
                val importedCount = result.accounts.size
                saveAccounts(accounts + result.accounts, {
                    searchQuery = ""
                    wipeAccountSecrets(result.accounts)
                    toast("$importedCount akun terimpor.")
                    showHome("brankas")
                }, {
                    wipeAccountSecrets(result.accounts)
                })
            }
            .show()
    }

    /**
     * Siapkan berkas backup untuk dibagikan di thread latar: cache
     * shared lama dibersihkan, berkas baru ditulis dan diverifikasi
     * baca-ulang, baru pemilih berbagi dibuka di thread utama selama
     * sesi masih sama dan brankas masih terbuka.
     */
    private fun shareBackup() {
        if (!store.exists()) return toast("Brankas belum dibuat.")
        val token = session.current()
        dataExecutor.execute {
            try {
                val dir = File(cacheDir, "shared").apply { mkdirs() }
                dir.listFiles()?.forEach { it.delete() }
                val bytes = store.readVaultBytes()
                val file = File(dir, "backup.brankasbackup")
                file.writeBytes(bytes)
                val written = file.inputStream().use {
                    readBytesCapped(it, VaultStore.MAX_VAULT_BYTES, "Berkas backup")
                }
                VaultFile.fromJson(JSONObject(written.toString(Charsets.UTF_8)))
                require(written.contentEquals(bytes)) { "Backup tidak utuh" }
                handler.post {
                    if (!session.isCurrent(token) || vaultKey == null ||
                        isFinishing || isDestroyed
                    ) return@post
                    val uri = androidx.core.content.FileProvider.getUriForFile(
                        this, "$packageName.fileprovider", file
                    )
                    suppressAutoLockUntil = System.currentTimeMillis() + 3 * 60 * 1000
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "application/octet-stream"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        putExtra(Intent.EXTRA_SUBJECT, "Backup terenkripsi Brankas Akun")
                        putExtra(Intent.EXTRA_TEXT, "Backup Brankas Akun terenkripsi.")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(intent, "Bagikan backup"))
                }
            } catch (e: Exception) {
                handler.post {
                    if (session.isCurrent(token)) {
                        toast("Gagal menyiapkan backup: ${e.message}")
                    }
                }
            }
        }
    }

    /** Bersihkan berkas cache shared sisa sesi sebelumnya. */
    private fun cleanupSharedCache() {
        dataExecutor.execute {
            runCatching {
                File(cacheDir, "shared").listFiles()?.forEach { it.delete() }
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_DRIVE_CONSENT) {
            if (resultCode == RESULT_OK && vaultKey != null) {
                DriveBackup.setEnabled(this)
                uploadDriveNow()
            } else if (resultCode == RESULT_OK) {
                DriveBackup.setEnabled(this)
                routeAfterGoogleSession("Brankas terkunci. Buka dulu untuk backup Drive.")
            } else {
                toast("Izin Google Drive tidak diberikan; backup lokal tetap berjalan.")
            }
            return
        }
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        // Ekspor/template/impor Excel hanya untuk brankas terbuka; bila
        // sempat terkunci selama pemilih berkas tampil, jangan lanjutkan.
        // Impor backup tetap boleh dari layar terkunci (jalur pulihkan).
        if (requestCode in setOf(REQUEST_EXPORT, REQUEST_TEMPLATE_EXCEL, REQUEST_IMPORT_EXCEL) &&
            vaultKey == null
        ) {
            routeAfterGoogleSession("Brankas terkunci. Buka dulu, lalu coba lagi.")
            return
        }
        when (requestCode) {
            REQUEST_EXPORT -> runBusy("Mengekspor backup terenkripsi…", {
                val bytes = store.readVaultBytes()
                contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                    ?: throw IllegalStateException("File tujuan tidak dapat dibuka")
                // Verifikasi baca-ulang: ekspor hanya dianggap selesai
                // bila berkas tujuan terbaca kembali utuh dan sah.
                val written = contentResolver.openInputStream(uri)?.use {
                    readBytesCapped(it, VaultStore.MAX_VAULT_BYTES, "Berkas backup")
                } ?: throw IllegalStateException("Hasil ekspor tidak dapat diverifikasi")
                VaultFile.fromJson(JSONObject(written.toString(Charsets.UTF_8)))
                require(written.contentEquals(bytes)) { "Hasil ekspor tidak utuh" }
            }, { toast("Backup diekspor.") }, { toast("Ekspor gagal: ${it.message}") })
            REQUEST_IMPORT -> runBusy("Membaca file backup…", {
                val bytes = contentResolver.openInputStream(uri)?.use { input ->
                    readBytesCapped(input, 5L * 1024 * 1024, "File backup")
                } ?: throw IllegalStateException("File tidak dapat dibuka")
                val imported = VaultFile.fromJson(JSONObject(bytes.toString(Charsets.UTF_8)))
                bytes to imported
            }, { (bytes, imported) -> askImportCredential(bytes, imported) }, {
                toast("File backup tidak valid: ${it.message}")
            })
            REQUEST_IMPORT_EXCEL -> {
                val existingSnapshot = accounts.map { it.copy() }
                runBusy("Membaca file Excel…", {
                    val bytes = contentResolver.openInputStream(uri)?.use {
                        readBytesCapped(
                            it, ExcelImport.MAX_XLSX_BYTES.toLong(), "File Excel"
                        )
                    } ?: throw IllegalStateException("File tidak dapat dibuka")
                    ExcelImport.parse(bytes, existingSnapshot)
                    }, { result -> confirmExcelImport(result) }, {
                    toast("File Excel tidak valid: ${it.message}")
                })
            }
            REQUEST_TEMPLATE_EXCEL -> runBusy("Menyimpan template Excel…", {
                contentResolver.openOutputStream(uri)?.use { it.write(ExcelImport.templateBytes()) }
                    ?: throw IllegalStateException("File tujuan tidak dapat dibuka")
            }, { toast("Template Excel tersimpan.") }, { toast("Gagal menyimpan template: ${it.message}") })
        }
    }

    private fun askImportCredential(bytes: ByteArray, imported: VaultFile) {
        if (!AuthGatePolicy.canImportBackup(currentGoogleEmail(), imported.email)) {
            bytes.fill(0)
            infoDialog("Email tidak cocok", "Backup untuk ${imported.email}. Masuk dengan akun Google tersebut.")
            return
        }
        dialogBuilder()
            .setTitle("Buka backup")
            .setMessage("${imported.email} • brankas aktif belum ditimpa.")
            .setItems(arrayOf("Master password", "Recovery key")) { _, which ->
                showImportCredentialInput(bytes, imported, which == 1)
            }
            .setNegativeButton("Batal") { _, _ -> bytes.fill(0) }
            .setOnCancel { bytes.fill(0) }
            .show()
    }

    private fun showImportCredentialInput(bytes: ByteArray, imported: VaultFile, useRecovery: Boolean) {
        val (rootView, layout) = root()
        title(layout, "Verifikasi backup", imported.email)
        val credential = input(
            layout,
            if (useRecovery) "Recovery key" else "Master password",
            password = !useRecovery,
            multiline = useRecovery,
            icon = if (useRecovery) "key" else "lock",
            sensitive = useRecovery
        )
        button(layout, "Periksa backup") {
            val value = credential.text.toString()
            val importedSnapshot = imported.snapshot()
            runBusy("Memeriksa backup…", {
                val key = if (useRecovery) {
                    val recovery = VaultCrypto.parseRecoveryKey(value)
                    try { VaultCrypto.unwrapKey(recovery, importedSnapshot.recoveryWrapped, RECOVERY_AAD) }
                    finally { recovery.fill(0) }
                } else {
                    val kek = VaultCrypto.deriveKey(value.toCharArray(), importedSnapshot.masterSalt, importedSnapshot.iterations)
                    val unwrapped = try {
                        VaultCrypto.unwrapKey(kek, importedSnapshot.masterWrapped, MASTER_AAD)
                    } finally { kek.fill(0) }
                    // Pulih dengan master password membungkus ulang ke
                    // iterasi penuh bila backup lama di bawah standar.
                    if (importedSnapshot.iterations < VaultCrypto.MASTER_ITERATIONS) {
                        val salt = VaultCrypto.randomBytes(32)
                        val newKek = VaultCrypto.deriveKey(
                            value.toCharArray(), salt, VaultCrypto.MASTER_ITERATIONS
                        )
                        try {
                            importedSnapshot.masterSalt = salt
                            importedSnapshot.iterations = VaultCrypto.MASTER_ITERATIONS
                            importedSnapshot.masterWrapped =
                                VaultCrypto.wrapKey(newKek, unwrapped, MASTER_AAD)
                        } finally { newKek.fill(0) }
                    }
                    unwrapped
                }
                val decrypted = store.decryptAccounts(importedSnapshot, key)
                val restoredBytes = if (!useRecovery &&
                    imported.iterations < VaultCrypto.MASTER_ITERATIONS
                ) {
                    importedSnapshot.toJson().toString(2).toByteArray(Charsets.UTF_8)
                } else {
                    bytes.copyOf()
                }
                PendingImport(restoredBytes, importedSnapshot, key, decrypted)
            }, { pending ->
                bytes.fill(0)
                pendingImport = pending
                dialogBuilder()
                    .setTitle("Pulihkan backup?")
                    .setMessage("${pending.importedAccounts.size} akun • ${pending.importedVault.email}. Brankas aktif akan diganti.")
                    .setNegativeButton("Batal") { _, _ ->
                        wipePendingImport()
                        if (vaultKey != null) showHome() else showUnlock()
                    }
                    .setOnCancel {
                        wipePendingImport()
                        if (vaultKey != null) showHome() else showUnlock()
                    }
                    .setPositiveDanger()
                    .setPositiveButton("Lanjut") { _, _ -> showImportPin() }
                    .show()
            }, { toast("Backup tidak dapat dibuka.") })
        }
        linkButton(layout, "Batal") {
            bytes.fill(0)
            if (vaultKey != null) showHome() else routeAfterGoogleSession()
        }
        setScreen(rootView) { showImportCredentialInput(bytes, imported, useRecovery) }
    }

    private fun showImportPin() {
        val pending = pendingImport ?: return
        val (rootView, layout) = root()
        title(layout, "PIN baru", "Untuk HP ini.")
        val pin = input(layout, "PIN 6 digit", pin = true)
        val pin2 = input(layout, "Ulangi PIN", pin = true)
        val pulihkanButton = button(layout, "Pulihkan") {
            val value = pin.text.toString()
            if (value.length != 6 || !value.all { it.isDigit() }) {
                return@button invalidField(pin, "PIN harus tepat 6 digit angka.")
            }
            if (value != pin2.text.toString()) {
                return@button invalidField(pin2, "PIN belum sama.")
            }
            if (isWeakPin(value)) {
                return@button invalidField(pin, "PIN terlalu mudah ditebak. Pilih PIN lain.")
            }
            val token = session.current()
            val bytesCopy = pending.bytes.copyOf()
            val keyCopy = pending.importedKey.copyOf()
            val vaultSnapshot = pending.importedVault.snapshot()
            val accountsSnapshot = pending.importedAccounts.map { it.copy() }
            runBusy("Memulihkan backup…", {
                // Urutan aman: vault baru ditulis dulu; bila PIN gagal
                // disimpan, PIN lama dinonaktifkan (bukan dibiarkan
                // menunjuk kunci lama) dan pengguna masuk master.
                requireSession(token)
                store.writeVaultBytes(bytesCopy)
                val pinOk = runCatching { store.savePin(value.toCharArray(), keyCopy) }
                    .onFailure { store.disablePin() }.isSuccess
                Triple(vaultSnapshot, keyCopy, pinOk) to accountsSnapshot
            }, { (done, doneAccounts) ->
                vault = done.first
                vaultKey = done.second
                accounts = doneAccounts.toMutableList()
                wipePendingImport()
                BackupJobService.schedule(this)
                requestNotificationPermission()
                toast(
                    if (done.third) "Backup dipulihkan."
                    else "Backup dipulihkan, PIN dinonaktifkan. Buat PIN baru di Setting."
                )
                showHome()
            }, {
                keyCopy.fill(0)
                toast("Pemulihan gagal: ${it.message}")
            })
        }
        chainIme(listOf(pin, pin2)) { pulihkanButton.performClick() }
        setScreen(rootView) { showImportPin() }
    }

    /**
     * Cek update otomatis paling sering sekali per 6 jam sesudah brankas
     * terbuka; diam saja bila tidak ada update atau sumber tidak terjangkau.
     */
    private fun maybeAutoCheckUpdate() {
        val prefs = getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE)
        val last = prefs.getLong(KEY_LAST_UPDATE_CHECK, 0L)
        if (System.currentTimeMillis() - last < 6 * 60 * 60 * 1000L) return
        prefs.edit().putLong(KEY_LAST_UPDATE_CHECK, System.currentTimeMillis()).apply()
        val token = session.current()
        networkExecutor.execute {
            val update = runCatching { checkForUpdate(this) }.getOrNull()
            if (update != null) handler.post {
                if (vaultKey != null && session.isCurrent(token)) offerUpdate(update)
            }
        }
    }

    /**
     * Cek update atas permintaan pengguna dari menu Setting.
     *
     * @param manual true bila dipicu ketukan pengguna (hasil selalu dilaporkan).
     */
    private fun checkUpdate(manual: Boolean) {
        runBusy("Memeriksa pembaruan…", {
            checkForUpdate(this)
        }, { update ->
            if (update == null) {
                if (manual) toast("Sudah versi terbaru (${currentVersionName(this)}).")
            } else {
                offerUpdate(update)
            }
        }, {
            if (manual) toast("Gagal memeriksa pembaruan. Periksa internet.")
        }, networkExecutor)
    }

    /**
     * Tawarkan update yang ditemukan; pengguna memilih unduh+pasang atau nanti.
     *
     * @param update rilis lebih baru yang ditemukan.
     */
    private fun offerUpdate(update: AppUpdate) {
        if (isFinishing || isDestroyed) return
        val fullNotes = update.changelog.lineSequence()
            .filterNot { it.startsWith("versionCode:") || it.startsWith("sha256:") }
            .joinToString("\n").trim()
        val notes = if (fullNotes.length > 600) {
            fullNotes.take(600).trimEnd() + "…"
        } else {
            fullNotes
        }
        dialogBuilder()
            .setTitle("Pembaruan ${update.versionName} tersedia")
            .setMessage(notes.ifBlank { "Versi baru Brankas Akun siap diunduh." })
            .setNegativeButton("Nanti saja", null)
            .setPositiveButton("Unduh & pasang") { _, _ -> downloadAndInstall(update) }
            .show()
    }

    /**
     * Unduh APK update lalu luncurkan pemasang sistem; bila izin pasang
     * dari sumber ini belum diberikan, arahkan ke pengaturan Android.
     *
     * @param update rilis yang akan dipasang.
     */
    private fun downloadAndInstall(update: AppUpdate) {
        if (!canInstallPackages(this)) {
            toast("Izinkan Brankas Akun memasang aplikasi, lalu coba lagi.")
            runCatching {
                startActivity(
                    Intent(
                        android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:$packageName")
                    )
                )
            }
            return
        }
        suppressAutoLockUntil = System.currentTimeMillis() + 3 * 60 * 1000
        val downloader = UpdateDownloader(this, update)
        val progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            isIndeterminate = true
            progressTintList = ColorStateList.valueOf(palette.accent)
            indeterminateTintList = ColorStateList.valueOf(palette.accent)
        }
        val detail = TextView(this).apply {
            text = "Menyiapkan unduhan…"
            textSize = 14f
            setTextColor(palette.muted)
            setPadding(0, dp(12), 0, 0)
            ViewCompat.setAccessibilityLiveRegion(
                this, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE
            )
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(progressBar)
            addView(detail)
        }
        val modal = dialogBuilder()
            .setTitle("Mengunduh pembaruan ${update.versionName}")
            .setView(content)
            .setCancelable(false)
            .setDismissOnNegative(false)
        modal.setNegativeButton("Batalkan") { _, _ ->
            downloader.cancel()
            detail.text = "Membatalkan unduhan…"
            modal.negativeButton?.apply {
                setEnabledDimmed(this, false)
                text = "Membatalkan…"
            }
        }
        val dialog = modal.create()
        dialog.show()
        modal.styleWindow(dialog)
        val token = session.current()
        networkExecutor.execute {
            try {
                val apk = downloader.download { progress ->
                    handler.post {
                        if (isFinishing || isDestroyed || !dialog.isShowing) {
                            return@post
                        }
                        // Unduhan lambat tidak boleh memicu kunci otomatis.
                        suppressAutoLockUntil =
                            System.currentTimeMillis() + 3 * 60 * 1000
                        val percent = progress.percent
                        if (percent != null) {
                            progressBar.isIndeterminate = false
                            progressBar.progress = percent
                        } else {
                            progressBar.isIndeterminate = true
                        }
                        detail.text = formatDownloadProgress(progress)
                    }
                }
                handler.post {
                    dialog.dismiss()
                    if (!session.isCurrent(token) || vaultKey == null ||
                        isFinishing || isDestroyed
                    ) {
                        // Pemasang tidak diluncurkan saat terkunci;
                        // ditawarkan lagi sesudah brankas dibuka.
                        pendingDownloadedUpdate = update to apk
                        return@post
                    }
                    runCatching { installUpdateApk(this, apk) }
                        .onFailure { toast("Gagal membuka pemasang: ${it.message}") }
                }
            } catch (e: DownloadCancelledException) {
                handler.post {
                    dialog.dismiss()
                    if (session.isCurrent(token)) toast("Unduhan dibatalkan.")
                }
            } catch (e: Exception) {
                handler.post {
                    dialog.dismiss()
                    if (session.isCurrent(token)) {
                        toast("Unduhan gagal: ${e.message}")
                    }
                }
            }
        }
    }

    /**
     * Tawarkan memasang update yang selesai diunduh saat brankas
     * terkunci, sesudah brankas dibuka kembali.
     */
    private fun offerPendingDownloadedUpdate() {
        val pending = pendingDownloadedUpdate ?: return
        if (vaultKey == null || isFinishing || isDestroyed) return
        pendingDownloadedUpdate = null
        val (update, apk) = pending
        if (!apk.exists()) return
        dialogBuilder()
            .setTitle("Pembaruan ${update.versionName} siap dipasang")
            .setMessage("Unduhan selesai saat brankas terkunci. Pasang sekarang?")
            .setNegativeButton("Nanti saja", null)
            .setPositiveButton("Pasang") { _, _ ->
                runCatching { installUpdateApk(this, apk) }
                    .onFailure { toast("Gagal membuka pemasang: ${it.message}") }
            }
            .show()
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
        }
    }

    companion object {
        private const val MASTER_AAD = "brankas-akun-master-wrap-v1"
        private const val RECOVERY_AAD = "brankas-akun-recovery-wrap-v1"
        private const val REQUEST_EXPORT = 1001
        private const val REQUEST_IMPORT = 1002
        private const val REQUEST_NOTIFICATIONS = 1003
        private const val REQUEST_IMPORT_EXCEL = 1004
        private const val REQUEST_TEMPLATE_EXCEL = 1005
        private const val REQUEST_DRIVE_CONSENT = 1006
        private const val UI_PREFS = "ui_prefs"
        private const val KEY_DARK = "dark_mode"
        private const val KEY_ELEMENT_SIZE = "element_size"
        private const val KEY_LAST_UPDATE_CHECK = "last_update_check"
        // Extra breathing room below the status bar on every screen.
        private const val CONTENT_TOP_EXTRA_DP = 18
        private const val BOTTOM_NAV_HEIGHT_DP = 72
        private const val BOTTOM_NAV_MARGIN_DP = 12
        private const val TAG_BOTTOM_NAV = "brankas_bottom_nav"
        private const val TAG_ACCOUNT_LIST = "brankas_account_list"
        private const val TAG_AVATAR = "akun_avatar"
        private const val TAG_SERVICE = "akun_layanan"
        private const val TAG_USERNAME = "akun_username"
        private const val TAG_CATEGORY = "akun_kategori"
        private const val TAG_URL = "akun_url"
        private const val TAG_NOTE = "akun_catatan"
        private const val TAG_PASSWORD = "akun_password"
        private const val TAG_EYE_BOX = "akun_mata"
        private const val TAG_EYE_ON = "akun_mata_terbuka"
        private const val TAG_EYE_OFF = "akun_mata_tertutup"
        private const val TAG_COPY_USER = "akun_salin_username"
        private const val TAG_COPY_PASS = "akun_salin_password"
        private const val TAG_EDIT = "akun_edit"
        private const val TAG_DELETE = "akun_hapus"
    }
}
