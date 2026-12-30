@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nuvio.tv.ui.screens.player

import android.content.Context
import android.opengl.GLES20
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram

/** Single pass on the decoded SDR video. No frame readback, history or per-frame allocation. */
internal class SportVideoEffect : GlEffect {
    @Volatile var compare = true

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram {
        if (useHdr) throw VideoFrameProcessingException("Sport effect requires SDR")
        return try {
            Program(this)
        } catch (e: Exception) {
            throw VideoFrameProcessingException.from(e)
        }
    }

    private class Program(private val effect: SportVideoEffect) : BaseGlShaderProgram(false, 1) {
        private val gl = GlProgram(VERTEX, FRAGMENT).apply {
            setBufferAttribute("position", GlUtil.getNormalizedCoordinateBounds(), 4)
        }

        override fun configure(inputWidth: Int, inputHeight: Int): Size {
            if (!SportPolicy.supported(inputWidth, inputHeight, -1f, false, false)) {
                throw VideoFrameProcessingException("Sport input changed dimensions")
            }
            val w = SportPolicy.outputWidth(inputWidth, inputHeight)
            val h = (inputHeight * w + inputWidth / 2) / inputWidth
            gl.setFloatsUniform("pixel", floatArrayOf(1f / inputWidth, 1f / inputHeight))
            gl.setFloatUniform("strength", if (w > inputWidth) 0.46f else 0.28f)
            return Size(w, h)
        }

        override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
            try {
                gl.use()
                gl.setSamplerTexIdUniform("image", inputTexId, 0)
                gl.setFloatUniform("split", if (effect.compare) 0.5f else -1f)
                gl.bindAttributesAndUniforms()
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                GlUtil.checkGlError()
            } catch (e: Exception) {
                throw VideoFrameProcessingException.from(e, presentationTimeUs)
            }
        }

        override fun release() {
            try {
                gl.delete()
            } catch (e: Exception) {
                throw VideoFrameProcessingException.from(e)
            } finally {
                super.release()
            }
        }
    }

    companion object {
        private const val VERTEX = """
            attribute vec4 position;
            varying highp vec2 uv;
            void main() {
                gl_Position = position;
                uv = position.xy * 0.5 + 0.5;
            }
        """

        // Luma-only detail from four neighbours. Ignore flat noise, fade on hard edges,
        // and clamp to the neighbourhood to avoid bright outlines around the ball.
        private const val FRAGMENT = """
            precision highp float;
            varying highp vec2 uv;
            uniform sampler2D image;
            uniform vec2 pixel;
            uniform float split;
            uniform float strength;
            float y(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }
            void main() {
                vec4 original = texture2D(image, uv);
                if (abs(uv.x - split) < 0.0009) {
                    gl_FragColor = vec4(0.94, 0.94, 0.94, 1.0);
                    return;
                }
                if (uv.x < split) {
                    gl_FragColor = original;
                    return;
                }
                vec2 dx = vec2(pixel.x, 0.0), dy = vec2(0.0, pixel.y);
                float a = y(texture2D(image, uv - dx).rgb);
                float b = y(texture2D(image, uv + dx).rgb);
                float c = y(texture2D(image, uv - dy).rgb);
                float d = y(texture2D(image, uv + dy).rgb);
                float mid = y(original.rgb);
                float lo = min(mid, min(min(a,b), min(c,d)));
                float hi = max(mid, max(max(a,b), max(c,d)));
                float rangeY = hi - lo;
                float gain = smoothstep(0.018, 0.095, rangeY)
                           * (1.0 - smoothstep(0.32, 0.80, rangeY));
                float detail = mid - (a + b + c + d) * 0.25;
                float delta = clamp(detail * strength * gain, lo - mid, hi - mid);
                gl_FragColor = vec4(clamp(original.rgb + delta, 0.0, 1.0), original.a);
            }
        """
    }
}
