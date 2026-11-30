package dev.codecircle.core.codeforces;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CfSamplesTest {

    @Test
    void readsTheLinePerDivLayout() {
        String html = """
                <div class="problem-statement"><div class="sample-tests"><div class="sample-test">
                <div class="input"><div class="title">Input</div><pre>
                <div class="test-example-line test-example-line-even test-example-line-0">3</div><div class="test-example-line test-example-line-even test-example-line-0">1 2 3</div><div class="test-example-line test-example-line-odd test-example-line-1">a &lt; b</div></pre></div>
                <div class="output"><div class="title">Output</div><pre>
                YES
                </pre></div>
                <div class="input"><div class="title">Input</div><pre>
                <div class="test-example-line test-example-line-even test-example-line-0">1</div></pre></div>
                <div class="output"><div class="title">Output</div><pre>
                NO
                </pre></div>
                </div></div></div>""";

        var samples = CfSamples.parse(html);

        assertThat(samples).hasSize(2);
        assertThat(samples.get(0).input()).isEqualTo("3\n1 2 3\na < b\n");
        assertThat(samples.get(0).output()).isEqualTo("YES\n");
        assertThat(samples.get(1).input()).isEqualTo("1\n");
        assertThat(samples.get(1).output()).isEqualTo("NO\n");
    }

    @Test
    void readsTheOldBrLayout() {
        String html = """
                <div class="problem-statement"><div class="input"><div class="title">Input</div><pre>2<br />5 7<br /></pre></div>
                <div class="output"><div class="title">Output</div><pre>12<br /></pre></div></div>""";

        var samples = CfSamples.parse(html);

        assertThat(samples).singleElement().satisfies(s -> {
            assertThat(s.input()).isEqualTo("2\n5 7\n");
            assertThat(s.output()).isEqualTo("12\n");
        });
    }

    @Test
    void interactiveProblemsHaveNoSamplesToRun() {
        assertThat(CfSamples.parse("<div class=\"problem-statement\">no samples here</div>")).isEmpty();
    }
}
