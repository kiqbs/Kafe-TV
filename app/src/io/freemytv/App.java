package io.freemytv;

import android.app.Application;

/** Gives Prefs a context in every process. */
public class App extends Application {
    @Override public void onCreate() {
        super.onCreate();
        Prefs.init(this);
        Place.init(this);
        if (Prefs.topContent().equals(Prefs.TOP_NONE) || !Recs.hasKey(this)) Photos.warmClock(this);
    }
}
