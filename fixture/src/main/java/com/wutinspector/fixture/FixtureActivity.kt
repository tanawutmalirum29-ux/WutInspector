package com.wutinspector.fixture

import android.app.Activity
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** Owned test fixture: deterministic visible action; no data collection. */
class FixtureActivity:Activity(){
    override fun onCreate(state:Bundle?){
        super.onCreate(state)
        val layout=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
        val title=TextView(this).apply{text="Inspector test fixture";textSize=24f}
        val result=TextView(this).apply{text="Counter: 0"}
        var count=0
        val button=Button(this).apply{text="Increment";setOnClickListener{result.text="Counter: "+(++count)}}
        layout.addView(title);layout.addView(result);layout.addView(button);setContentView(layout)
    }
}
