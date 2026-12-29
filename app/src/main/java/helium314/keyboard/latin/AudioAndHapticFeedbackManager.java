/*
 * Copyright (C) 2012 The Android Open Source Project
 * modified
 * SPDX-License-Identifier: Apache-2.0 AND GPL-3.0-only
 */

package helium314.keyboard.latin;

import android.content.ContentResolver;
import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.os.Build;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.provider.Settings;
import android.view.View;

import helium314.keyboard.event.HapticEvent;
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode;
import helium314.keyboard.latin.common.Constants;
import helium314.keyboard.latin.settings.SettingsValues;

/**
 * Reliable cross-OEM audio and haptic feedback manager.
 * Uses VibratorManager (API 31+) and USAGE_MEDIA / USAGE_ALARM attributes so Samsung One UI
 * never drops keypress haptics with `ignored_for_settings` when system screen-touch haptics are off.
 */
public final class AudioAndHapticFeedbackManager {
    private Context mAppContext;
    private AudioManager mAudioManager;
    private Vibrator mVibrator;

    private SettingsValues mSettingsValues;
    private boolean mSoundOn;
    private boolean mDoNotDisturb;

    private static final AudioAndHapticFeedbackManager sInstance =
            new AudioAndHapticFeedbackManager();

    public static AudioAndHapticFeedbackManager getInstance() {
        return sInstance;
    }

    private AudioAndHapticFeedbackManager() {
    }

    public static void init(final Context context) {
        sInstance.initInternal(context);
    }

    private void initInternal(final Context context) {
        mAppContext = context.getApplicationContext();
        mAudioManager = (AudioManager) mAppContext.getSystemService(Context.AUDIO_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            final VibratorManager vm = (VibratorManager) mAppContext.getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
            mVibrator = (vm != null) ? vm.getDefaultVibrator() : (Vibrator) mAppContext.getSystemService(Context.VIBRATOR_SERVICE);
        } else {
            mVibrator = (Vibrator) mAppContext.getSystemService(Context.VIBRATOR_SERVICE);
        }
    }

    public void performHapticAndAudioFeedback(
        final int code,
        final View viewToPerformHapticFeedbackOn,
        final HapticEvent hapticEvent
    ) {
        performHapticFeedback(viewToPerformHapticFeedbackOn, hapticEvent);
        performAudioFeedback(code, hapticEvent);
    }

    public boolean hasVibrator() {
        return mVibrator != null && mVibrator.hasVibrator();
    }

    private int selectBestActiveVibrationUsage() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || mAppContext == null) {
            return VibrationAttributes.USAGE_MEDIA;
        }
        try {
            final ContentResolver cr = mAppContext.getContentResolver();
            final int mediaInt = Settings.System.getInt(cr, "media_vibration_intensity", 2);
            if (mediaInt > 0) {
                return VibrationAttributes.USAGE_MEDIA;
            }
            final int touchOn = Settings.System.getInt(cr, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1);
            final int hapticInt = Settings.System.getInt(cr, "haptic_feedback_intensity", 2);
            if (touchOn != 0 && hapticInt > 0) {
                return VibrationAttributes.USAGE_HARDWARE_FEEDBACK;
            }
            // Fallback when both Touch interactions and Media vibration are zeroed in One UI settings
            return VibrationAttributes.USAGE_ALARM;
        } catch (Throwable ignored) {
            return VibrationAttributes.USAGE_MEDIA;
        }
    }

    @SuppressWarnings("deprecation")
    public void vibrate(final long milliseconds) {
        if (mVibrator == null || milliseconds <= 0) {
            return;
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                final int amp = Math.min(255, Math.max(135, (int) (135 + milliseconds * 4)));
                final VibrationEffect effect = VibrationEffect.createOneShot(milliseconds, amp);
                final VibrationAttributes attrs = VibrationAttributes.createForUsage(selectBestActiveVibrationUsage());
                mVibrator.vibrate(effect, attrs);
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                final int amp = Math.min(255, Math.max(135, (int) (135 + milliseconds * 4)));
                final VibrationEffect effect = VibrationEffect.createOneShot(milliseconds, amp);
                final AudioAttributes audioAttrs = new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build();
                mVibrator.vibrate(effect, audioAttrs);
            } else {
                mVibrator.vibrate(milliseconds);
            }
        } catch (Throwable ignored) {
            try {
                mVibrator.vibrate(milliseconds);
            } catch (Throwable ignored2) {
            }
        }
    }

    public void performPreviewTick() {
        final long dur = (mSettingsValues != null && mSettingsValues.mKeypressVibrationDuration > 0)
                ? mSettingsValues.mKeypressVibrationDuration
                : 20L;
        vibrate(dur);
    }

    private boolean reevaluateIfSoundIsOn() {
        if (mSettingsValues == null || !mSettingsValues.mSoundOn || mAudioManager == null || mDoNotDisturb) {
            return false;
        }
        return mAudioManager.getRingerMode() == AudioManager.RINGER_MODE_NORMAL;
    }

    public void performAudioFeedback(final int code, final HapticEvent hapticEvent) {
        if (mAudioManager == null || !mSoundOn || hapticEvent != HapticEvent.KEY_PRESS) {
            return;
        }
        final int sound = switch (code) {
            case KeyCode.DELETE -> AudioManager.FX_KEYPRESS_DELETE;
            case Constants.CODE_ENTER -> AudioManager.FX_KEYPRESS_RETURN;
            case Constants.CODE_SPACE -> AudioManager.FX_KEYPRESS_SPACEBAR;
            default -> AudioManager.FX_KEYPRESS_STANDARD;
        };
        mAudioManager.playSoundEffect(sound, mSettingsValues.mKeypressSoundVolume);
    }

    public void performHapticFeedback(final View viewToPerformHapticFeedbackOn, final HapticEvent hapticEvent) {
        if (mSettingsValues == null || !mSettingsValues.mVibrateOn
                || (mDoNotDisturb && !mSettingsValues.mVibrateInDndMode)) {
            return;
        }
        if (hapticEvent == HapticEvent.NO_HAPTICS || !hasVibrator()) {
            return;
        }

        final long baseMs = (mSettingsValues.mKeypressVibrationDuration > 0)
                ? mSettingsValues.mKeypressVibrationDuration
                : 20L;

        final long pulseMs = switch (hapticEvent) {
            case KEY_LONG_PRESS -> Math.min(60L, baseMs + 12L);
            case KEY_REPEAT, GESTURE_MOVE -> Math.max(8L, baseMs / 2L);
            default -> baseMs;
        };
        vibrate(pulseMs);
    }

    public void onSettingsChanged(final SettingsValues settingsValues) {
        mSettingsValues = settingsValues;
        mSoundOn = reevaluateIfSoundIsOn();
    }

    public void onRingerModeChanged(boolean doNotDisturb) {
        mDoNotDisturb = doNotDisturb;
        mSoundOn = reevaluateIfSoundIsOn();
    }
}
