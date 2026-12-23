package com.musichub.app

import android.content.Context

/** The Rust side for work Android starts itself, with the app closed or open (app/src/android.rs). Slow: never on the main thread. */
object Aside {
  init {
    System.loadLibrary("music_hub_lib")
  }

  /** The app's data folder, where Rust keeps its settings. */
  fun dir(ctx: Context): String = ctx.dataDir.path

  @JvmStatic external fun wishCheck(ctx: Context, dir: String): String
}
