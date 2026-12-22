package com.replaybox.core.health

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SharedPrefsCiHealthStoreTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun `gives back the last answer`() {
        assertThat(SharedPrefsCiHealthStore(context).read()).isNull()

        SharedPrefsCiHealthStore(context).write("""{"live": []}""")

        assertThat(SharedPrefsCiHealthStore(context).read()).isEqualTo("""{"live": []}""")
    }
}
