package kz.lifeops.phone

import android.app.Activity
import android.os.Bundle
import android.widget.ScrollView
import android.widget.TextView

/**
 * Why LifeOps reads health data. Health Connect opens it from its permission
 * screen (Android 13 and earlier: ACTION_SHOW_PERMISSIONS_RATIONALE; 14 and
 * later: VIEW_PERMISSION_USAGE); without it Health Connect refuses to ask.
 */
class HealthRationaleActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val padding = (16 * resources.displayMetrics.density).toInt()
        setContentView(ScrollView(this).apply {
            addView(TextView(this@HealthRationaleActivity).apply {
                setPadding(padding, padding, padding, padding)
                textSize = 16f
                text = TEXT
            })
        })
    }

    companion object {
        const val TEXT =
            "LifeOps читает из Health Connect сон, шаги, вес и состав тела, пульс и тренировки, только для вас.\n\n" +
                "Записи хранятся на телефоне и на вашем компьютере (по кабелю), с названием приложения, которое их записало. " +
                "Ничего не записывается в Health Connect и не отправляется третьим лицам. " +
                "Облачной модели ИИ уходят только итоги за день: часы сна, шаги, вес, пульс в покое, минуты тренировок.\n\n" +
                "Доступ можно отозвать в Health Connect в любой момент."
    }
}
