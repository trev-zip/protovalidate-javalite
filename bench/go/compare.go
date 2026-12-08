package main

import (
	"bufio"
	"fmt"
	"math"
	"os"
	"strconv"
	"strings"
)

// The implementations a comparison has columns for, in order, and their headings.
var implementations = []struct{ name, heading string }{
	{"javalite", "JavaLite"},
	{"javalite-message", "JavaLite, message"},
	{"java", "Java"},
	{"java-decode", "Java, decoding"},
	{"java-cel", "Java, CEL rules"},
	{"go", "Go"},
	{"go-decode", "Go, decoding"},
	{"go-cel", "Go, CEL rules"},
}

// The benchmarks that protovalidate-javalite has no result for: its runtime has no CEL parser or
// checker, so it compiles no expressions, and plans them (cel_plan) instead.
var javaliteless = []string{"cel_compile/"}

type result struct {
	median float64
	check  string
}

// compare writes a Markdown table of the results of runs, a row per benchmark, with the ratios of
// JavaLite's median time to Java's and Go's (decoding the message too, where they validate one).
// The results whose checks disagree with JavaLite's, and the benchmarks JavaLite has no result
// for but should, are marked with "!", and fail the comparison.
func compare(paths []string) error {
	var order []string
	results := map[string]map[string]result{}
	for _, path := range paths {
		file, err := os.Open(path)
		if err != nil {
			return err
		}
		scanner := bufio.NewScanner(file)
		for scanner.Scan() {
			fields := strings.Split(scanner.Text(), "\t")
			if len(fields) != 5 {
				file.Close()
				return fmt.Errorf("%s: malformed line %q", path, scanner.Text())
			}
			median, err := strconv.ParseFloat(fields[2], 64)
			if err != nil {
				file.Close()
				return fmt.Errorf("%s: %w", path, err)
			}
			if results[fields[0]] == nil {
				order = append(order, fields[0])
				results[fields[0]] = map[string]result{}
			}
			results[fields[0]][fields[1]] = result{median, fields[4]}
		}
		file.Close()
		if err := scanner.Err(); err != nil {
			return err
		}
	}

	out := bufio.NewWriter(os.Stdout)
	defer out.Flush()
	fmt.Fprint(out, "| Benchmark |")
	for _, impl := range implementations {
		fmt.Fprintf(out, " %s |", impl.heading)
	}
	fmt.Fprint(out, " JavaLite / Java | JavaLite / Go |\n|---|")
	for range implementations {
		fmt.Fprint(out, "--:|")
	}
	fmt.Fprint(out, "--:|--:|\n")
	disagree := false
	for _, name := range order {
		row := results[name]
		javalite, hasJavalite := row["javalite"]
		fmt.Fprintf(out, "| `%s` |", name)
		for _, impl := range implementations {
			r, ok := row[impl.name]
			switch {
			case !ok && impl.name == "javalite" && expectsJavalite(name):
				disagree = true
				fmt.Fprint(out, " ! missing |")
			case !ok:
				fmt.Fprint(out, " |")
			case hasJavalite && r.check != javalite.check:
				disagree = true
				fmt.Fprintf(out, " %s ! `%s` |", duration(r.median), r.check)
			default:
				fmt.Fprintf(out, " %s |", duration(r.median))
			}
		}
		for _, side := range []string{"java", "go"} {
			base, ok := row[side+"-decode"]
			if !ok {
				base, ok = row[side]
			}
			if hasJavalite && ok && base.median > 0 {
				fmt.Fprintf(out, " %s |", ratio(javalite.median/base.median))
			} else {
				fmt.Fprint(out, " |")
			}
		}
		fmt.Fprint(out, "\n")
	}
	if disagree {
		fmt.Fprint(out, "\n! JavaLite's result differs, or JavaLite has none.\n")
		return fmt.Errorf("the implementations disagree")
	}
	return nil
}

// expectsJavalite reports whether protovalidate-javalite runs the benchmark name.
func expectsJavalite(name string) bool {
	for _, prefix := range javaliteless {
		if strings.HasPrefix(name, prefix) {
			return false
		}
	}
	return true
}

// ratio formats a ratio to two significant digits, or as a whole number, without an exponent.
func ratio(r float64) string {
	if r >= 10 {
		return fmt.Sprintf("%.0f×", r)
	}
	digits := 1
	if r > 0 {
		digits = max(1, 1-int(math.Floor(math.Log10(r))))
	}
	return strconv.FormatFloat(r, 'f', digits, 64) + "×"
}

// duration formats nanoseconds in the largest unit that keeps them at least 1.
func duration(ns float64) string {
	switch {
	case ns >= 1e9:
		return fmt.Sprintf("%.2f s", ns/1e9)
	case ns >= 1e6:
		return fmt.Sprintf("%.2f ms", ns/1e6)
	case ns >= 1e3:
		return fmt.Sprintf("%.2f µs", ns/1e3)
	default:
		return fmt.Sprintf("%.0f ns", ns)
	}
}
