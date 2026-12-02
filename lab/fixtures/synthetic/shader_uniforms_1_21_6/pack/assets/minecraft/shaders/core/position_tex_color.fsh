#version 150

uniform sampler2D Sampler0;

uniform vec4 ColorModulator;
uniform mat4 ModelViewMat;
uniform mat4 ProjMat;
uniform vec2 ScreenSize;

in vec2 texCoord0;
in vec4 vertexColor;

out vec4 fragColor;

void main() {
    vec2 uv = gl_FragCoord.xy / ScreenSize;
    vec4 clip = ProjMat * ModelViewMat * vec4(uv, 0.0, 1.0);
    fragColor = texture(Sampler0, texCoord0) * vertexColor * ColorModulator * clip.w;
}
